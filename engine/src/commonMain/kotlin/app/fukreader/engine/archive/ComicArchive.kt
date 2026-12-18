package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority
import kotlinx.serialization.Serializable

@Serializable
data class PageEntry(
    val name: String,
    val method: Int,
    val offset: Long,
    /** First byte after everything that belongs to this entry. */
    val end: Long,
    val compressedSize: Long,
    val size: Long,
    val crc: Long,
) {
    val span: Long get() = end - offset
}

/** The readable pages of a .cbz or .cbr, in reading order. Small enough to cache as JSON. */
@Serializable
data class ComicArchive(
    val pages: List<PageEntry>,
    /** For .cbr: the archive's opening bytes in hex, needed to unpack a page by itself. */
    val prefix: String = "",
    /** Pages can only be unpacked in order, all together. Rare. */
    val solid: Boolean = false,
) {
    /** Turns the raw bytes of an entry (its header included) into image bytes. */
    fun extract(entry: PageEntry, raw: ByteArray): ByteArray {
        if (entry.method != RarIndex.RAR) return unzip(entry, raw)
        val head = ByteArray(prefix.length / 2) { prefix.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val data = unrar(head + raw, entry.size.toInt()) ?: throw CorruptArchive("Damaged page ${entry.name}")
        if (data.size.toLong() != entry.size) throw CorruptArchive("Damaged page ${entry.name}")
        return data
    }

    companion object {
        // Central directories run about 70 bytes a page, so one tail read nearly always has it all.
        private const val TAIL = 64L * 1024

        /** Reads only the index at the end of the file. Usually a single request. */
        suspend fun open(source: ByteSource, priority: Priority, name: String = "", found: (ComicArchive) -> Boolean = { true }): ComicArchive {
            if (source.size < 22) throw CorruptArchive("Not a comic archive")
            // Extensions are often wrong, so the content decides; the name only says which end to look at first.
            if (name.endsWith(".cbr", true) && priority == Priority.OPEN) return RarIndex.fast(source, priority) ?: openZip(source, priority)
            if (name.endsWith(".cbr", true) && priority == Priority.COVER) return RarIndex.fast(source, priority, Priority.PEEK, 5) { found(it) } ?: openZip(source, priority)
            if (name.endsWith(".cbr", true)) return if (isRar(source, priority)) rar(source, priority, found) else openZip(source, priority)
            return try { openZip(source, priority) } catch (e: CorruptArchive) { if (isRar(source, priority)) rar(source, priority, found) else throw e }
        }

        private suspend fun rar(source: ByteSource, priority: Priority, found: (ComicArchive) -> Boolean) = if (priority == Priority.OPEN) RarIndex.fast(source, priority)!! else RarIndex(source, priority).read(found)

        private suspend fun isRar(source: ByteSource, priority: Priority) = RarIndex.matches(source.read(0, 8, priority))

        private suspend fun openZip(source: ByteSource, priority: Priority): ComicArchive {
            val tailStart = maxOf(0, source.size - TAIL)
            var tail = source.read(tailStart, source.size - tailStart, priority)
            var eocd = findEnd(tail)
            var base = tailStart
            if (eocd < 0 && tailStart > 0) { // a comment of up to 64 KB can push the record further up
                base = maxOf(0, source.size - 2 * TAIL)
                tail = source.read(base, source.size - base, priority)
                eocd = findEnd(tail)
            }
            if (eocd < 0) throw CorruptArchive("Not a ZIP file, or the end is missing")

            var count = tail.u16(eocd + 10).toLong()
            var dirSize = tail.u32(eocd + 12)
            var dirOffset = tail.u32(eocd + 16)
            var dirEnd = base + eocd
            if (count == 0xFFFFL || dirSize == MAX32 || dirOffset == MAX32) {
                val loc = eocd - 20
                if (loc >= 0 && tail.u32(loc) == 0x07064b50L) {
                    val at = tail.u64(loc + 8)
                    val rec = if (at >= base) tail.copyOfRange((at - base).toInt(), eocd) else source.read(at, 56, priority)
                    if (rec.size < 56 || rec.u32(0) != 0x06064b50L) throw CorruptArchive("Damaged ZIP64 record")
                    count = rec.u64(32); dirSize = rec.u64(40); dirOffset = rec.u64(48)
                    dirEnd = at
                }
            }
            // Files with data prepended have every offset shifted by the same amount.
            val shift = dirEnd - dirSize - dirOffset
            val dirStart = dirOffset + shift
            if (dirStart < 0 || dirSize < 0 || dirSize > 256L * 1024 * 1024 || dirStart + dirSize > source.size) throw CorruptArchive("Damaged ZIP index")
            val dir = if (dirStart >= base) tail.copyOfRange((dirStart - base).toInt(), (dirStart - base + dirSize).toInt())
            else source.read(dirStart, dirSize, priority)
            return parse(dir, count, shift, dirStart)
        }

        private fun parse(dir: ByteArray, count: Long, shift: Long, dirStart: Long): ComicArchive {
            class Raw(val name: String, val method: Int, val flags: Int, val crc: Long, val packed: Long, val size: Long, val offset: Long)
            val all = ArrayList<Raw>()
            var p = 0
            while (all.size < count && p + 46 <= dir.size) {
                if (dir.u32(p) != 0x02014b50L) throw CorruptArchive("Damaged ZIP index")
                val nameLen = dir.u16(p + 28); val extraLen = dir.u16(p + 30); val commentLen = dir.u16(p + 32)
                if (p + 46 + nameLen + extraLen > dir.size) throw CorruptArchive("Damaged ZIP index")
                var packed = dir.u32(p + 20); var size = dir.u32(p + 24); var offset = dir.u32(p + 42)
                var x = p + 46 + nameLen; val xEnd = x + extraLen
                while (x + 4 <= xEnd) {
                    val len = dir.u16(x + 2)
                    if (dir.u16(x) == 1) {
                        var v = x + 4
                        if (size == MAX32 && v + 8 <= xEnd) { size = dir.u64(v); v += 8 }
                        if (packed == MAX32 && v + 8 <= xEnd) { packed = dir.u64(v); v += 8 }
                        if (offset == MAX32 && v + 8 <= xEnd) offset = dir.u64(v)
                    }
                    x += 4 + len
                }
                all += Raw(dir.decodeToString(p + 46, p + 46 + nameLen), dir.u16(p + 10), dir.u16(p + 8), dir.u32(p + 16), packed, size, offset + shift)
                p += 46 + nameLen + extraLen + commentLen
            }
            val starts = all.map { it.offset }.sorted()
            val pages = all.filter { isPage(it.name) && it.size > 0 }
                .onEach { if (it.flags and 1 != 0) throw CorruptArchive("This comic is password protected") }
                .map { r ->
                    val i = starts.binarySearch(r.offset)
                    val next = starts.getOrNull(i + 1) ?: dirStart
                    // Skip dead space left behind by tools that edit archives in place.
                    val end = minOf(next, r.offset + 30 + r.name.length * 4 + r.packed + 8 * 1024)
                    PageEntry(r.name, r.method, r.offset, end, r.packed, r.size, r.crc)
                }
                .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            if (pages.isEmpty()) throw CorruptArchive("No pages found in this file")
            return ComicArchive(pages)
        }

        private fun findEnd(b: ByteArray): Int {
            var i = b.size - 22
            while (i >= 0) {
                if (b[i] == 0x50.toByte() && b.u32(i) == 0x06054b50L && i + 22 + b.u16(i + 20) <= b.size) return i
                i--
            }
            return -1
        }

        private fun unzip(entry: PageEntry, raw: ByteArray): ByteArray {
            if (raw.size < 30 || raw.u32(0) != 0x04034b50L) throw CorruptArchive("Damaged page ${entry.name}")
            val start = 30 + raw.u16(26) + raw.u16(28)
            val end = start + entry.compressedSize
            if (end > raw.size) throw CorruptArchive("Damaged page ${entry.name}")
            val data = when (entry.method) {
                0 -> raw.copyOfRange(start, end.toInt())
                8 -> inflate(raw, start, entry.compressedSize.toInt(), entry.size.toInt())
                else -> throw CorruptArchive("Unsupported compression in ${entry.name}")
            }
            if (data.size.toLong() != entry.size || crc32(data) != entry.crc) throw CorruptArchive("Damaged page ${entry.name}")
            return data
        }

        private const val MAX32 = 0xFFFFFFFFL
    }
}

private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

internal fun isPage(path: String): Boolean {
    val name = path.substringAfterLast('/')
    return !name.startsWith('.') && !path.startsWith("__MACOSX/") && "/__MACOSX/" !in path && name.substringAfterLast('.', "").lowercase() in IMAGES
}

/** Files the app can read. */
fun isComicFile(name: String) = !name.startsWith(".") && (name.endsWith(".cbz", true) || name.endsWith(".cbr", true))

/** Unpacks the only file in a RAR archive held in memory. */
internal expect fun unrar(archive: ByteArray, size: Int): ByteArray?
/** Unpacks every file of an archive in order. Only needed for solid ones. */
internal expect fun unrarAll(archive: ByteArray, page: (name: String, data: ByteArray) -> Unit)
internal expect fun inflate(src: ByteArray, offset: Int, length: Int, size: Int): ByteArray
internal expect fun crc32(data: ByteArray): Long

internal fun ByteArray.u8(i: Int) = this[i].toInt() and 255
internal fun ByteArray.u16(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
internal fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
private fun ByteArray.u64(i: Int) = u32(i) or (u32(i + 4) shl 32)

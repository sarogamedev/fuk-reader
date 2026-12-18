package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority

/**
 * The cover of a comic in a single request. Both formats put a file's header right before its data, so reading from the start
 * finds the first header and its picture in one go, and stops when the picture is complete. But files can be stored in any
 * order: some scan groups shuffle them, some put the cover last. So the first one only counts if it is page 0; a page 1
 * may have a page 0 further on. Null if it isn't; nothing but the header has been downloaded then.
 */
internal suspend fun firstPicture(source: ByteSource, priority: Priority): ByteArray? {
    val head = Head(source.size); var found: ComicArchive? = null; var look = 4L * 1024; var lost = false
    suspend fun search() {
        found = try { first(head, priority) } catch (_: NotYet) { look = head.filled * 4L; return } catch (_: CorruptArchive) { null }?.takeIf { pageNumber(it.pages[0].name) == 0 }
        lost = found == null
    }
    try {
        source.stream(0, minOf(source.size, MOST), priority) { buf, n ->
            head.add(buf, n)
            if (found == null && head.filled >= look) search()
            if (lost || found?.let { head.filled >= it.pages[0].end } == true) throw Enough()
        }
    } catch (_: Enough) { }
    if (!lost && found == null) search()
    val archive = found ?: return null; val page = archive.pages[0]
    val have = head.bytes.copyOfRange(page.offset.toInt(), minOf(page.end, head.filled.toLong()).toInt())
    return archive.extract(page, if (page.end <= head.filled) have else have + source.read(head.filled.toLong(), page.end - head.filled, priority))
}

/** The number a scan is filed under: "Saga 012 (2013)-004.jpg" → 4, "P00001.jpg" → 1, "-000b.jpg" → null, a second cover. */
internal fun pageNumber(path: String): Int? =
    Regex("(\\d+)([a-z]?)$").find(path.substringAfterLast('/').substringBeforeLast('.').lowercase().trimEnd(')', ' '))?.let { m -> if (m.groupValues[2].let { it.isEmpty() || it == "a" }) m.groupValues[1].toIntOrNull() else null }

/** Covers are rarely larger; the few that are take a second request. */
private const val MOST = 3L * 1024 * 1024
private class NotYet : Exception()

/** The part of a file that has arrived so far. */
private class Head(override val size: Long) : ByteSource {
    var bytes = ByteArray(256 * 1024); private set
    var filled = 0; private set
    fun add(b: ByteArray, n: Int) { if (filled + n > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, filled + n)); b.copyInto(bytes, filled, 0, n); filled += n }
    override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) {
        if (offset + length > filled) throw NotYet()
        sink(bytes.copyOfRange(offset.toInt(), (offset + length).toInt()), length.toInt())
    }
}

/** The first picture in the file. */
private suspend fun first(head: Head, priority: Priority): ComicArchive? {
    if (!RarIndex.matches(head.bytes)) return zipped(head)
    var one: ComicArchive? = null; RarIndex(head, priority).read { one = it; false }; return one
}

private fun zipped(head: Head): ComicArchive? {
    val b = head.bytes; var at = 0
    while (true) {
        if (at + 30 > head.filled) throw NotYet()
        if (b.u32(at) != 0x04034b50L) return null
        val flags = b.u16(at + 6); val packed = b.u32(at + 18); val size = b.u32(at + 22); val names = b.u16(at + 26); val data = at + 30 + names + b.u16(at + 28)
        if (flags and 9 != 0 || packed == 0xFFFFFFFFL || data + packed > Int.MAX_VALUE / 2) return null // encrypted, or the sizes come after the data
        if (data > head.filled) throw NotYet()
        val name = b.decodeToString(at + 30, at + 30 + names)
        if (isPage(name) && size > 0) return ComicArchive(listOf(PageEntry(name, b.u16(at + 8), at.toLong(), data + packed, packed, size, b.u32(at + 14))))
        at = (data + packed).toInt()
    }
}

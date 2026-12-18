package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority

/**
 * Reads the page list of a .cbr by hopping from one file header to the next, skipping the data between them.
 * Comic archives are almost never "solid", so every page can then be fetched and unpacked by itself.
 */
internal class RarIndex(private val source: ByteSource, private val priority: Priority, private val wanted: (String) -> Boolean = ::isPage) {
    private var window = ByteArray(0)
    private var windowAt = 0L

    /** [firstOnly] stops at the first picture: enough for a cover. */
    suspend fun read(firstOnly: Boolean = false): ComicArchive {
        val sig = bytes(0, 8) ?: throw CorruptArchive("Not a comic archive")
        val v5 = sig[6].toInt() == 1
        val pages = ArrayList<PageEntry>()
        var at = if (v5) 8L else 7L
        var prefix = ByteArray(0); var solid = false
        while (at < source.size) {
            val b = (if (v5) block5(at) else block4(at)) ?: break
            if (b.encrypted) throw CorruptArchive("This comic is password protected")
            if (b.type == MAIN) { prefix = bytes(0, b.dataAt.toInt())!!; solid = b.solid }
            if (b.type == END) break
            val end = b.dataAt + b.packed
            if (b.type == FILE && !b.folder && wanted(b.name) && b.size > 0) {
                if (b.split) throw CorruptArchive("This comic is split over several files")
                if (end > source.size) { if (pages.isEmpty()) throw CorruptArchive("The file ends early"); break }
                if (b.solid) solid = true
                pages += PageEntry(b.name, RAR, at, end, b.packed, b.size, b.crc)
                if (firstOnly) break
            }
            if (end <= at) throw CorruptArchive("Damaged RAR index")
            at = end
        }
        if (pages.isEmpty()) throw CorruptArchive("No pages found in this file")
        return ComicArchive(pages.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }, prefix.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }, solid)
    }

    private class Block(
        val type: Int, val dataAt: Long, val packed: Long, val size: Long = 0, val crc: Long = 0, val name: String = "",
        val folder: Boolean = false, val solid: Boolean = false, val split: Boolean = false, val encrypted: Boolean = false,
    )

    // RAR 1.5 – 4: fixed little-endian fields
    private suspend fun block4(at: Long): Block? {
        val h = bytes(at, 7) ?: return null
        val type = h.u8(2); val flags = h.u16(3); val length = h.u16(5)
        if (length < 7) throw CorruptArchive("Damaged RAR index")
        val b = bytes(at, maxOf(length, 11).coerceAtMost((source.size - at).toInt())) ?: return null
        return when (type) {
            0x73 -> Block(MAIN, at + length, 0, solid = flags and 8 != 0, encrypted = flags and 0x80 != 0, split = flags and 1 != 0)
            0x7b -> Block(END, at + length, 0)
            0x74 -> {
                val big = flags and 0x100 != 0; val nameLen = b.u16(26); val nameAt = if (big) 40 else 32
                val raw = b.copyOfRange(nameAt, minOf(nameAt + nameLen, b.size))
                val name = raw.copyOf(raw.indexOf(0).let { if (it < 0) raw.size else it }).decodeToString().replace('\\', '/')
                Block(
                    FILE, at + length, b.u32(7) + if (big) b.u32(32) shl 32 else 0, b.u32(11) + if (big) b.u32(36) shl 32 else 0, b.u32(16), name,
                    folder = flags and 0xe0 == 0xe0, solid = flags and 0x10 != 0, split = flags and 3 != 0, encrypted = flags and 4 != 0,
                )
            }
            else -> Block(OTHER, at + length, if (flags and 0x8000 != 0 && b.size >= 11) b.u32(7) else 0)
        }
    }

    // RAR 5: variable-length numbers
    private suspend fun block5(at: Long): Block? {
        val start = bytes(at, 7) ?: return null
        val c = Cursor(start, 4); val length = c.next(); val headAt = at + c.at
        val b = bytes(headAt, length.toInt().also { if (it !in 2..0x200000) throw CorruptArchive("Damaged RAR index") }) ?: return null
        val r = Cursor(b, 0); val type = r.next().toInt(); val flags = r.next().toInt()
        val extra = if (flags and 1 != 0) r.next() else 0; val packed = if (flags and 2 != 0) r.next() else 0
        val dataAt = headAt + length
        return when (type) {
            1 -> { val f = r.next().toInt(); Block(MAIN, dataAt, packed, solid = f and 4 != 0) }
            2 -> {
                val f = r.next().toInt(); val size = r.next(); r.next()
                if (f and 2 != 0) r.at += 4
                val crc = if (f and 4 != 0) b.u32(r.at).also { r.at += 4 } else 0
                val method = r.next(); r.next(); val n = r.next().toInt()
                Block(
                    FILE, dataAt, packed, size, crc, b.decodeToString(r.at, r.at + n), folder = f and 1 != 0, solid = method and 0x40 != 0L, split = flags and 0x18 != 0,
                    encrypted = extra > 0 && encrypted5(b, (length - extra).toInt()),
                )
            }
            4 -> Block(OTHER, dataAt, 0, encrypted = true)
            5 -> Block(END, dataAt, 0)
            else -> Block(OTHER, dataAt, packed)
        }
    }

    private fun encrypted5(b: ByteArray, from: Int): Boolean {
        val c = Cursor(b, from)
        while (c.at < b.size) { val n = c.next().toInt(); val end = c.at + n; if (n <= 0 || end > b.size) return false; if (c.next() == 1L) return true; c.at = end }
        return false
    }

    private class Cursor(val b: ByteArray, var at: Int) {
        fun next(): Long {
            var v = 0L; var shift = 0
            while (true) {
                if (at >= b.size || shift > 63) throw CorruptArchive("Damaged RAR index")
                val x = b[at++].toInt(); v = v or ((x and 127).toLong() shl shift); if (x and 128 == 0) return v
                shift += 7
            }
        }
    }

    /** Small reads out of a small window, so a header costs at most one request. */
    private suspend fun bytes(at: Long, n: Int): ByteArray? {
        if (at + n > source.size) return null
        if (at < windowAt || at + n > windowAt + window.size) {
            window = source.read(at, minOf(maxOf(WINDOW, n.toLong()), source.size - at), priority); windowAt = at
        }
        val from = (at - windowAt).toInt()
        return window.copyOfRange(from, from + n)
    }

    companion object {
        const val RAR = 100
        private const val MAIN = 1; private const val FILE = 2; private const val END = 3; private const val OTHER = 4
        private const val WINDOW = 1024L
        fun matches(b: ByteArray) = b.size >= 7 && b[0] == 0x52.toByte() && b[1] == 0x61.toByte() && b[2] == 0x72.toByte() && b[3] == 0x21.toByte() && b[4] == 0x1a.toByte() && b[5] == 7.toByte()
    }
}

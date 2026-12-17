package app.fukreader.engine.archive

/** Orders "page 2" before "page 10", ignoring case. */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
                val si = i; val sj = j
                while (i < a.length && a[i].isAsciiDigit()) i++
                while (j < b.length && b[j].isAsciiDigit()) j++
                val x = a.substring(si, i).trimStart('0'); val y = b.substring(sj, j).trimStart('0')
                if (x.length != y.length) return x.length - y.length
                val c = x.compareTo(y); if (c != 0) return c
                // Equal values: fewer leading zeros first, but only as a last resort.
            } else {
                // A path separator sorts first, so "ch1/…" stays ahead of "ch1 extra/…".
                val c = weight(a[i]) - weight(b[j]); if (c != 0) return c
                i++; j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun weight(c: Char) = if (c == '/') 0 else c.lowercaseChar().code + 1
    private fun Char.isAsciiDigit() = this in '0'..'9'
}

package app.fukreader.engine.library

enum class SourceKind { DRIVE, LOCAL }
enum class OfflineState { NONE, QUEUED, READY, FAILED }

data class Position(val page: Int, val count: Int, val finished: Boolean, val updated: Long)

data class Issue(
    val id: String, val titleId: String, val titleName: String, val source: SourceKind, val fileName: String, val location: String?,
    val size: Long, val version: String, val added: Long, val fresh: Boolean, val pageCount: Int?,
    val position: Position?, val offline: OfflineState, val root: String? = null, private val named: IssueName = IssueName.parse(fileName, titleName),
) {
    /** "#08", or null when the file name holds no number. */
    val number: String? get() = named.number
    /** In a reading list of several series each issue goes by its own name. */
    val label: String get() = named.full ?: if (named.number != null) "Issue ${named.number}" else named.stem
    val longLabel: String get() = named.full ?: if (named.number != null) "$titleName ${named.number}" else named.stem
    /** Short text for buttons. */
    val short: String get() = named.full ?: named.number ?: label
    val isRead get() = position?.finished == true
    val isReading get() = position != null && !position.finished
    val isNew get() = fresh && position == null
    /** 0..1 through the issue. */
    val fraction: Float get() = position?.let { if (it.finished) 1f else (it.page + 1f) / it.count.coerceAtLeast(1) } ?: 0f
    val cacheKey: String get() = version
    /** The comic this is an issue of, whatever folder it lies in. */
    val series: String get() = named.series.ifEmpty { titleName }
    val year: Int? get() = named.year
    internal val of: Int? get() = named.of
    internal val value: Float? get() = named.number?.drop(1)?.toFloatOrNull()
    internal fun within(titleId: String, titleName: String) = copy(titleId = titleId, titleName = titleName, named = named.alone())
}

data class Title(val id: String, val name: String, val path: String, val source: SourceKind, val issues: List<Issue>) {
    val size = issues.sumOf { it.size }
    val readCount = issues.count { it.isRead }
    val newCount = issues.count { it.isNew }
    val added = issues.maxOf { it.added }
    val lastRead = issues.maxOfOrNull { it.position?.updated ?: 0 } ?: 0
    val cover get() = issues.first()
    /** Put together from issues that may lie in several folders. */
    val isSeries get() = id.startsWith(SERIES)
    /** Names this series, and this run of it, among everything looked up. */
    val factKey by lazy { seriesKey(issues[0].series) + "|" + (issues.mapNotNull { it.year }.minOrNull() ?: "") }
    val isFinished get() = readCount == issues.size
    val isUnread get() = issues.all { it.position == null }
    val isReading get() = !isFinished && !isUnread
    /** Where "Continue" goes: the issue in progress, else the first unread one. */
    val next: Issue get() = issues.filter { it.isReading }.maxByOrNull { it.position!!.updated } ?: issues.firstOrNull { !it.isRead } ?: issues.first()
}

data class Library(val titles: List<Title> = emptyList(), val loaded: Boolean = false) {
    val issues by lazy { titles.flatMap { it.issues } }
    val continueReading by lazy { issues.filter { it.isReading }.sortedByDescending { it.position!!.updated } }
    val fresh by lazy { issues.filter { it.isNew }.sortedByDescending { it.added } }
    val offline by lazy { issues.filter { it.offline != OfflineState.NONE } }
    /** Every issue again, collected by comic. */
    val series by lazy { collectSeries(titles) }
    fun title(id: String) = (if (id.startsWith(SERIES)) series else titles).firstOrNull { it.id == id }
    fun issue(id: String) = issues.firstOrNull { it.id == id }
}

/** Finds the issue number in names such as "Saga 012 (2013) (digital).cbz" or "One Piece v02 ch. 10.5.cbz". */
data class IssueName(val stem: String, val number: String?, val full: String? = null, val series: String = "", val year: Int? = null, /** "03 (of 09)" */ val of: Int? = null) {
    /** Among issues of its own series the series name needn't be repeated. */
    internal fun alone() = if (full == "$series $number") copy(full = null) else this

    companion object {
        private val EXTENSION = Regex("""\.cb[zr]$""", RegexOption.IGNORE_CASE)
        private val BRACKETS = Regex("""\([^)]*\)|\[[^]]*]|\{[^}]*\}""")
        private val HASH = Regex("""#\s*(\d+(?:\.\d+)?)""")
        private val WORD = Regex("""(?:\b|_)(?:issue|chapter|ch|no|ep)[\s._-]*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        private val VOLUME = Regex("""(?:\b|_)(?:volume|vol|v)[\s._-]*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        private val PLAIN = Regex("""(?<![\w.])(\d+(?:\.\d+)?)(?![\w])""")
        private val ATTACHED = Regex("""(?<=\p{L})(\d{2,4})$""")
        private val ORDER = Regex("""^(\d{1,4})(?:\s*[-.]\s+|\s+)(?=\S)""")
        private val YEAR = Regex("""\((?:[^()]*\D)?((?:19|20)\d{2})\b[^()]*\)""")
        private val OF = Regex("""\(\s*of\s+(\d{1,4})\s*\)""", RegexOption.IGNORE_CASE)
        private val SITE = Regex("""\S+\.(?:info|com|net|org)\b""", RegexOption.IGNORE_CASE)

        private fun stem(fileName: String) = fileName.replace(EXTENSION, "").replace('_', ' ').trim()
        private fun find(core: String) = HASH.find(core) ?: WORD.find(core) ?: PLAIN.findAll(core).lastOrNull() ?: VOLUME.find(core) ?: ATTACHED.find(core.trim()) // "ImmortalHulk034"
        private fun format(raw: String) = "#" + raw.substringBefore('.').trimStart('0').ifEmpty { "0" }.let { if ('.' in raw) it else it.padStart(2, '0') } + if ('.' in raw) "." + raw.substringAfter('.') else ""

        fun parse(fileName: String, title: String): IssueName {
            val stem = stem(fileName)
            var core = stem.replace(BRACKETS, " ").trim()
            // "Title 2099 004": numbers that belong to the title are not issue numbers.
            if (core.startsWith(title, ignoreCase = true)) core = core.drop(title.length)
            return IssueName(stem, find(core)?.groupValues?.get(1)?.let(::format))
        }

        /** The series a file belongs to: "Saga 012 (2013).cbz" → "Saga". */
        fun series(fileName: String): String = split(stem(fileName)).first

        /** Series, number, and anything that follows, such as "A story". */
        private class Parts(val series: String, val number: String?, val rest: String, val unnamed: Boolean) { operator fun component1() = series; operator fun component2() = number; operator fun component3() = rest; val first get() = series; val second get() = number }
        private fun split(stem: String): Parts {
            val core = stem.replace(BRACKETS, " ").replace(SITE, " "); val found = find(core)
            val cut = listOfNotNull(found, HASH.find(core), WORD.find(core), VOLUME.find(core)).minOfOrNull { it.range.first } ?: core.length
            fun tidy(s: String) = s.replace(Regex("\\s+"), " ").trim(' ', '-', ',', '.')
            val before = tidy(core.take(cut))
            return Parts(before.ifEmpty { tidy(core) }, found?.groupValues?.get(1)?.let(::format), if (found == null) "" else tidy(core.substring(found.range.last + 1)), before.isEmpty())
        }

        /** True when the files are numbered in reading order in front of their names: "036 Old Man Logan 001". */
        fun isReadingList(fileNames: List<String>): Boolean = fileNames.size >= 3 && fileNames.count { n ->
            val s = stem(n).replace(BRACKETS, " ").trim(); ORDER.find(s)?.let { m -> s.drop(m.value.length).any(Char::isLetter) } == true
        } >= fileNames.size * .8

        /**
         * Names every file of one title together. A run of a single series reads "Issue #08";
         * a story arc across many series reads "Old Man Logan #01", without its place in the list.
         */
        fun all(fileNames: List<String>, title: String): List<IssueName> {
            val listed = isReadingList(fileNames)
            val named = labelled(fileNames, title).mapIndexed { i, name ->
                val parts = split(stem(fileNames[i]).let { if (listed) it.replace(ORDER, "") else it })
                // "Saga/012.cbz": the folder is the only one that says which comic it is.
                name.copy(series = if (parts.unnamed) title else parts.series, year = YEAR.find(stem(fileNames[i]))?.groupValues?.get(1)?.toInt(), of = OF.find(fileNames[i])?.groupValues?.get(1)?.toInt())
            }
            // "Hulk (2018)" next to "Hulk 002 (2018)", "Hulk 003 (2018)" …: first issues are often filed without a number.
            return named.groupBy { seriesKey(it.series) }.values.flatMap { run ->
                val bare = run.filter { it.number == null }; val one = bare.singleOrNull()?.takeIf { b -> run.size >= 3 && run.none { it.number == "#01" } && run.any { it.number == "#02" } && seriesKey(BRACKETS.replace(b.stem, "")) == seriesKey(b.series) && run.all { (it.year ?: 9999) >= (b.year ?: 0) } }
                if (one == null) run else run.map { if (it === one) it.copy(number = "#01", full = it.full?.let { f -> "$f #01" }) else it }
            }.associateBy { it.stem }.let { m -> named.map { m[it.stem] ?: it } }
        }

        private fun labelled(fileNames: List<String>, title: String): List<IssueName> {
            val listed = isReadingList(fileNames)
            val parts = fileNames.map { n -> split(stem(n).let { if (listed) it.replace(ORDER, "") else it }) }
            val mixed = parts.mapTo(HashSet()) { it.first.lowercase() }.size > 1 && (listed || parts.groupingBy { it.first.lowercase() }.eachCount().values.max() < fileNames.size * .8)
            if (!mixed) return fileNames.mapIndexed { i, n -> if (listed) IssueName(stem(n), parts[i].second) else parse(n, title) }
            return fileNames.mapIndexed { i, n -> val (series, number, rest) = parts[i]; IssueName(stem(n), number, listOfNotNull(series, number, rest.ifEmpty { null }).joinToString(" ")) }
        }
    }
}

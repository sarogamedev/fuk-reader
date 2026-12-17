package app.fukreader.engine.library

enum class SourceKind { DRIVE, LOCAL }
enum class OfflineState { NONE, QUEUED, READY, FAILED }

data class Position(val page: Int, val count: Int, val finished: Boolean, val updated: Long)

data class Issue(
    val id: String, val titleId: String, val titleName: String, val source: SourceKind, val fileName: String, val location: String?,
    val size: Long, val version: String, val added: Long, val fresh: Boolean, val pageCount: Int?,
    val position: Position?, val offline: OfflineState,
) {
    private val parsed = IssueName.parse(fileName, titleName)
    /** "#08", or null when the file name holds no number. */
    val number: String? get() = parsed.number
    val label: String get() = if (parsed.number != null) "Issue ${parsed.number}" else parsed.stem
    val longLabel: String get() = if (parsed.number != null) "$titleName ${parsed.number}" else parsed.stem
    val isRead get() = position?.finished == true
    val isReading get() = position != null && !position.finished
    val isNew get() = fresh && position == null
    /** 0..1 through the issue. */
    val fraction: Float get() = position?.let { if (it.finished) 1f else (it.page + 1f) / it.count.coerceAtLeast(1) } ?: 0f
    val cacheKey: String get() = version
}

data class Title(val id: String, val name: String, val path: String, val source: SourceKind, val issues: List<Issue>) {
    val size = issues.sumOf { it.size }
    val readCount = issues.count { it.isRead }
    val newCount = issues.count { it.isNew }
    val added = issues.maxOf { it.added }
    val lastRead = issues.maxOfOrNull { it.position?.updated ?: 0 } ?: 0
    val cover get() = issues.first()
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
    fun title(id: String) = titles.firstOrNull { it.id == id }
    fun issue(id: String) = issues.firstOrNull { it.id == id }
}

/** Finds the issue number in names such as "Saga 012 (2013) (digital).cbz" or "One Piece v02 ch. 10.5.cbz". */
data class IssueName(val stem: String, val number: String?) {
    companion object {
        private val BRACKETS = Regex("""\([^)]*\)|\[[^]]*]|\{[^}]*\}""")
        private val HASH = Regex("""#\s*(\d+(?:\.\d+)?)""")
        private val WORD = Regex("""(?:\b|_)(?:issue|chapter|ch|no|ep)[\s._-]*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        private val VOLUME = Regex("""(?:\b|_)(?:volume|vol|v)[\s._-]*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        private val PLAIN = Regex("""(?<![\w.])(\d+(?:\.\d+)?)(?![\w])""")

        fun parse(fileName: String, title: String): IssueName {
            val stem = fileName.replace(Regex("""\.cbz$""", RegexOption.IGNORE_CASE), "").replace('_', ' ').trim()
            var core = stem.replace(BRACKETS, " ").trim()
            // "Title 2099 004": numbers that belong to the title are not issue numbers.
            if (core.startsWith(title, ignoreCase = true)) core = core.drop(title.length)
            val found = HASH.find(core) ?: WORD.find(core) ?: PLAIN.findAll(core).lastOrNull() ?: VOLUME.find(core)
            val raw = found?.groupValues?.get(1) ?: return IssueName(stem, null)
            val whole = raw.substringBefore('.').trimStart('0').ifEmpty { "0" }.padStart(2, '0')
            return IssueName(stem, "#$whole" + if ('.' in raw) "." + raw.substringAfter('.') else "")
        }

        /** The title a loose file belongs to: "Saga 012 (2013).cbz" → "Saga". */
        fun series(fileName: String): String {
            val core = fileName.replace(Regex("""\.cbz$""", RegexOption.IGNORE_CASE), "").replace('_', ' ').replace(BRACKETS, " ")
            val cut = listOfNotNull(HASH.find(core), WORD.find(core), VOLUME.find(core), PLAIN.findAll(core).lastOrNull()).minOfOrNull { it.range.first } ?: core.length
            return core.take(cut).trim(' ', '-', ',', '.').replace(Regex("\\s+"), " ").ifEmpty { core.trim() }
        }
    }
}

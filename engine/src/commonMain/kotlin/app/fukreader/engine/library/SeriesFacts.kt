package app.fukreader.engine.library

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlin.math.abs
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path

/** What the Grand Comics Database says about a series. [count] is 0 if it doesn't know it. */
@Serializable
data class Fact(
    val id: Int = 0, val name: String = "", val publisher: String = "", val began: Int = 0, val ended: Int? = null, val count: Int = 0, val format: String = "",
    /** The issue numbers, looked up only when some seem to be missing: the count includes oddities such as #1.1. */
    val numbers: List<Int>? = null, val at: Long = 0,
) {
    val found get() = count > 0
    /** Still being published, so there may be more next month. */
    val ongoing get() = found && ended == null
    val url get() = "https://www.comics.org/series/$id/"
}

/**
 * Looks up series at comics.org, one request at a time. Without an account it answers [PER_HOUR] requests an hour, so
 * nothing is asked twice and as much as possible is learned from each: once the publisher of a few series is known, one
 * list of everything it started in a year settles most of the rest. A series that has ended is never asked about again;
 * one that is [Fact.ongoing] once a month, by its number, which is one small question. Only series names and years are sent, and nothing
 * at all until [enabled].
 */
class SeriesFacts(
    private val http: HttpClient, private val fs: FileSystem, private val file: Path, private val io: CoroutineDispatcher, scope: CoroutineScope,
    private val base: String = "https://www.comics.org/api/v2", private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    @Serializable private data class Publisher(val id: Int = 0, val name: String = "")
    @Serializable private data class Entry(
        val id: Int, val name: String, @SerialName("year_began") val began: Int = 0, @SerialName("year_ended") val ended: Int? = null, val country: String = "",
        val publisher: Publisher = Publisher(), @SerialName("publishing_format") val format: String = "", @SerialName("issue_count") val count: Int = 0,
    )
    @Serializable private data class Entries(val next: String? = null, val results: List<Entry> = emptyList())
    @Serializable private data class Numbered(val number: String = "")
    @Serializable private data class Numbers(val next: String? = null, val results: List<Numbered> = emptyList())
    @Serializable private data class Saved(val facts: Map<String, Fact> = emptyMap(), val lists: Map<String, List<Entry>> = emptyMap(), val asked: List<Long> = emptyList())

    private class Wanted(val key: String, val name: String, val year: Int?, val first: Int, val last: Int, val have: Set<Int>)
    private class Wait(val ms: Long) : Exception()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private var saved = Saved()
    private val wanted = MutableStateFlow<List<Wanted>>(emptyList())
    private val urgent = MutableStateFlow<String?>(null)
    val enabled = MutableStateFlow(false)

    private val _facts = MutableStateFlow<Map<String, Fact>>(emptyMap())
    /** By [Title.factKey]. */
    val facts: StateFlow<Map<String, Fact>> = _facts.asStateFlow()
    private val _left = MutableStateFlow(0)
    /** Series still to be looked up. */
    val left: StateFlow<Int> = _left.asStateFlow()

    init {
        scope.launch {
            withContext(io) { runCatching { saved = json.decodeFromString(load()) } }; _facts.value = saved.facts
            while (true) {
                enabled.first { it }
                val seen = wanted.value // before looking, or a change in between would go unnoticed
                val next = open(seen); _left.value = next.size
                if (next.isEmpty()) { wanted.first { it !== seen }; continue }
                try { look(next) }
                catch (e: CancellationException) { throw e }
                // A new series on the shelf may be settled by what is known already, so that ends the wait early.
                catch (e: Wait) { withTimeoutOrNull(e.ms) { wanted.first { it !== seen } } }
                catch (_: Exception) { delay(60_000) }
            }
        }
    }

    /** Series to look up. Those already known cost nothing. */
    fun want(titles: List<Title>) {
        wanted.value = titles.filter { it.isSeries }.mapNotNull { t ->
            val have = t.issues.mapNotNull { i -> i.value?.takeIf { it >= 1 && it % 1f == 0f }?.toInt() }.toSet().ifEmpty { return@mapNotNull null }
            Wanted(t.factKey, t.issues[0].series, t.issues.mapNotNull { it.year }.minOrNull(), have.min(), have.max(), have)
        }.distinctBy { it.key }
    }

    /** This one next: somebody is looking at it. */
    fun first(title: Title) { urgent.value = title.factKey }

    private fun open(all: List<Wanted>) = all.filter { w -> saved.facts[w.key].let { it == null || it.due(w) } }.sortedWith(compareBy({ it.key != urgent.value }, { saved.facts[it.key] != null }))

    /** An issue newer than the last one known is a sure sign that there is news. */
    private fun Fact.due(w: Wanted) = ongoing && now() - at > (if (w.last > count) 1 else 30) * DAY

    private suspend fun look(open: List<Wanted>) {
        saved.facts[open.first().key]?.let { f -> // only ongoing series are left
            val w = open.first(); val e = json.decodeFromString<Entry>(ask("series/${f.id}"))
            return settle(w, e)
        }
        // Everything the answers so far can settle.
        val settled = open.filter { it.key !in saved.facts }.mapNotNull { w -> if (asked(w)) match(w)?.let { w to it } else null }
        // First those that need no further question.
        (settled.firstOrNull { (w, e) -> !w.unclear(e) } ?: settled.firstOrNull())?.let { (w, e) -> return settle(w, e) }
        val w = open.first(); val home = saved.facts.values.filter { it.found }.groupingBy { it.publisher }.eachCount().maxByOrNull { it.value }?.key
        val id = home?.let { h -> saved.lists.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.publisher.name == h } }?.publisher?.id }
        // One list is cheaper than three names. The one being looked at doesn't wait for it, though.
        if (id != null && w.key != urgent.value) open.filter { it.key !in saved.facts }.flatMap { it.years().filter { y -> "$id/$y" !in saved.lists } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.let { (year, n) ->
            if (n >= 3) return learn("$id/$year", "publisher" to "$id", "year_began" to "$year")
        }
        val name = w.names().firstOrNull { "name:$it" !in saved.lists }
        if (name != null) return learn("name:$name", "name" to name)
        save(saved.copy(facts = saved.facts + (w.key to Fact(at = now()))))
    }

    /** True once everything that could hold the right answer has been asked for. */
    private fun asked(w: Wanted) = w.names().any { "name:$it" in saved.lists } || w.years().let { y -> y.isNotEmpty() && y.all { year -> saved.lists.keys.any { it.endsWith("/$year") } } }

    /** Years in which the series can have begun: #19 in 2015 came out monthly at the fastest, so not in 2015. */
    private fun Wanted.years(): List<Int> = if (year == null) emptyList() else (0..12).filter { d -> first in (if (d < 2) 1 else 12 * d - 11)..(12 * d + 12) && (d == 0 || first >= 5) }.map { year - it }

    /** What to search for. The site finds any name that contains the text, and writes "A: B" where files say "A - B": the first part finds both. */
    private fun Wanted.names(): List<String> {
        val head = name.split(" - ", ": ", ", ")[0].trim().removePrefix("The "); val short = head.split(" and ", " And ", " & ")[0].trim()
        return listOf(head, short).filter { it.length > 1 }.distinct()
    }

    private fun match(w: Wanted): Entry? {
        val key = seriesKey(w.name)
        return saved.lists.values.flatten().distinctBy { it.id }.filter { e ->
            seriesKey(e.name) == key && (w.year == null || e.began <= w.year && w.year - e.began <= 1 + (w.first - 1) / 6 && (e.ended == null || e.ended >= w.year - 1))
        }.minWithOrNull(compareBy(
            { if (it.country == "us") 0 else 1 }, { if (it.count >= w.last) 0 else 1 },
            // A monthly series that began some time in a year is at about #4 in that year, and at #13 or #14 in the next.
            { e -> if (w.year == null) -e.began.toFloat() else abs(w.first - (w.year - e.began).let { d -> if (d <= 0) 4f else 1 + 12.5f * d }) }, { -it.count },
        ))
    }

    /** Some seem to be missing: worth asking which numbers there are. */
    private fun Wanted.unclear(e: Entry) = last <= e.count && have.size != e.count

    private suspend fun settle(w: Wanted, e: Entry) {
        val numbers = if (w.unclear(e)) numbers(e) else null
        save(saved.copy(facts = saved.facts + (w.key to Fact(e.id, e.name, e.publisher.name, e.began, e.ended, e.count, e.format, numbers, now()))))
    }

    private suspend fun numbers(e: Entry): List<Int> {
        val out = LinkedHashSet<Int>(); var page = 1
        while (page <= 5) {
            val r = json.decodeFromString<Numbers>(ask("issues", "series" to "${e.id}", "variant_of" to "false", "page_size" to "200", "page" to "$page"))
            r.results.forEach { i -> i.number.toIntOrNull()?.takeIf { it >= 1 }?.let { out += it } }
            if (r.next == null) break; page++
        }
        return out.sorted()
    }

    private suspend fun learn(list: String, vararg query: Pair<String, String>) {
        val out = ArrayList<Entry>(); var page = 1
        while (page <= 4) {
            val r = json.decodeFromString<Entries>(ask("series", *query, "language" to "en", "publication_type" to MAGAZINE, "page_size" to "200", "page" to "$page"))
            out += r.results; if (r.next == null) break; page++
        }
        saved = saved.copy(lists = saved.lists + (list to out))
        // Somebody given up on may be in here: the site finds "1602: Witch Hunter" by publisher and year, but not as "1602 Witch Hunter".
        val found = wanted.value.filter { w -> saved.facts[w.key]?.found == false && match(w) != null }.map { it.key }
        save(saved.copy(facts = saved.facts - found.toSet()))
    }

    private suspend fun ask(what: String, vararg query: Pair<String, String>): String {
        val recent = saved.asked.filter { now() - it < HOUR }
        if (recent.size >= PER_HOUR) throw Wait(recent.min() + HOUR - now() + 1000)
        save(saved.copy(asked = recent + now()))
        val r = http.get("$base/$what/") { query.forEach { (k, v) -> parameter(k, v) }; header("Accept", "application/json"); header("User-Agent", "comic-reader/1.0") }
        when (val s = r.status.value) {
            200 -> return r.bodyAsText()
            429 -> throw Wait((r.headers["Retry-After"]?.toLongOrNull() ?: 3600).coerceIn(60, 6 * 3600) * 1000)
            in 400..499 -> throw Wait(HOUR) // the question is wrong or unwelcome: repeating it won't help
            else -> throw Exception("comics.org answered with error $s")
        }
    }

    /** Windows can refuse a file for a moment, while it is being replaced or scanned. Giving up at once would mean asking everything again. */
    private suspend fun load(): String {
        repeat(5) { try { return fs.read(file) { readUtf8() } } catch (e: FileNotFoundException) { if (!fs.exists(file)) throw e } catch (_: IOException) { }; delay(100) }
        return fs.read(file) { readUtf8() }
    }

    private suspend fun save(s: Saved) {
        saved = s; _facts.value = s.facts
        withContext(io) { runCatching { fs.createDirectories(file.parent!!); val tmp = file.parent!! / "${file.name}.tmp"; fs.write(tmp) { writeUtf8(json.encodeToString(s)) }; fs.atomicMove(tmp, file) } }
    }

    private companion object { const val MAGAZINE = "2" /* single issues, not collected books */; const val PER_HOUR = 28; const val HOUR = 3_600_000L; const val DAY = 24 * HOUR }
}

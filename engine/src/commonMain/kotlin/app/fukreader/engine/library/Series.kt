package app.fukreader.engine.library

import app.fukreader.engine.archive.NaturalOrder

internal const val SERIES = "series:"

/**
 * The same issues as on the shelf, collected by the comic they belong to instead of by folder: a reading list of sixty
 * series becomes sixty titles. The issues keep their ids, so positions and downloads are shared with the folder view.
 */
internal fun collectSeries(titles: List<Title>): List<Title> =
    titles.flatMap { t -> t.issues.map { it to t.name } }.groupBy { (i, _) -> i.source to seriesKey(i.series) }.flatMap { (key, all) ->
        val folders = all.associate { (i, folder) -> i.id to folder }
        val name = all.groupingBy { it.first.series }.eachCount().maxBy { it.value }.key
        val runs = splitRuns(all.map { it.first })
        runs.mapIndexed { n, run ->
            val years = run.mapNotNull { it.year }; val from = years.minOrNull(); val to = years.maxOrNull()
            val id = SERIES + key.first.name + ":" + key.second + if (n > 0) ":$n" else ""
            val shown = if (runs.size > 1 && from != null) "$name ($from)" else name
            val span = if (from == null) null else if (from == to) "$from" else "$from–$to"
            Title(
                id, shown, listOfNotNull(span, "In " + run.map { folders.getValue(it.id) }.distinct().joinToString()).joinToString(" · "), key.first,
                run.sortedWith { a, b -> compareValues(a.value ?: Float.MAX_VALUE, b.value ?: Float.MAX_VALUE).let { if (it != 0) it else NaturalOrder.compare(a.fileName, b.fileName) } }.map { it.within(id, shown) },
            )
        }
    }.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }

/** "The Punisher", "Punisher" and "X-Men: Blue", "X-Men - Blue" are the same comic. */
internal fun seriesKey(name: String) = name.lowercase().removePrefix("the ").replace("&", "and").filter { it.isLetterOrDigit() }.ifEmpty { name }

/**
 * Tells relaunches apart. A series that carries on into the next year is one run (#4 in 2015, #5 in 2016);
 * one whose numbers start over is another (#18 in 2015, then #1 in 2016).
 */
private fun splitRuns(issues: List<Issue>): List<List<Issue>> {
    val runs = ArrayList<MutableList<Issue>>()
    fun last(r: List<Issue>) = r.maxOf { it.value ?: -1f }
    /** How far [n] is beyond what could have come out by then. #17 a year after #1 is plausible; #17 months after #2 is not. */
    fun leap(r: List<Issue>, n: Float, year: Int) = last(r).let { l -> if (n - l <= 1f) -1f else (n - l - 2 - 18 * (year - r.maxOf { it.year!! })).coerceAtLeast(0f) }
    for (i in issues.filter { it.year != null }.sortedWith(compareBy({ it.year }, { it.value ?: Float.MAX_VALUE }))) {
        val n = i.value
        // An extra such as #0 can come out at any time and starts nothing new.
        val run = if (n == null || n < 1) runs.lastOrNull { r -> r.any { it.year == i.year } } ?: runs.lastOrNull()
        // The same number in the same year is a second copy or a second story, not a relaunch.
        else runs.firstOrNull { r -> r.any { it.value == n && it.year == i.year } } ?: runs.filter { last(it) < n }.minWithOrNull(compareBy({ leap(it, n, i.year!!) }, { r -> -r.maxOf { it.year!! } }))
        if (run != null) run += i else runs += arrayListOf(i)
    }
    // Without a year there is nothing to go by: fill a gap if there is one.
    for (i in issues.filter { it.year == null }) (runs.lastOrNull { r -> r.none { it.value == i.value } } ?: runs.lastOrNull() ?: ArrayList<Issue>().also { runs += it }) += i
    return runs
}

/**
 * Which issues of a series are here. [missing] goes by what the Grand Comics Database lists, if that is known ([fact]), else
 * by names such as "03 (of 09)". With neither, only gaps show, and issues after [last] may exist.
 */
class Holdings internal constructor(val first: Int, val last: Int, val here: Int, val total: Int?, val missing: List<Int>, val fact: Fact? = null) {
    /** There are more issues here than the database has, so it can't be about quite the same thing. */
    val disagrees = fact != null && total != null && last > total && missing.isEmpty()
    val complete = total != null && missing.isEmpty() && !disagrees
    /** "#03, #05–#08" */
    val missingText get() = buildList {
        var i = 0
        while (i < missing.size) { var j = i; while (j + 1 < missing.size && missing[j + 1] == missing[j] + 1) j++; add(if (j == i) number(missing[i]) else if (j == i + 1) number(missing[i]) + ", " + number(missing[j]) else number(missing[i]) + "–" + number(missing[j])); i = j + 1 }
    }.joinToString()
    companion object { fun number(n: Int) = "#" + n.toString().padStart(2, '0') }
}

/** Null for a folder, and for comics without numbers. */
fun Title.holdings(fact: Fact?): Holdings? {
    if (!isSeries) return null
    // #0 and #1.5 are extras: their absence says nothing.
    val have = issues.mapNotNull { i -> i.value?.takeIf { it >= 1 && it % 1f == 0f }?.toInt() }.toSet().ifEmpty { return null }; val last = have.max()
    if (fact != null && fact.found) {
        val all = fact.numbers?.ifEmpty { null } ?: (1..fact.count).toList()
        return Holdings(have.min(), last, have.size, all.size, if (last > all.last()) emptyList() else all.filter { it !in have }, fact).let { if (last > all.last()) Holdings(it.first, last, it.here, all.last(), emptyList(), fact) else it }
    }
    val total = issues.mapNotNull { it.of }.maxOrNull()?.takeIf { it >= last }
    return Holdings(have.min(), last, have.size, total, ((if (total != null) 1 else have.min())..(total ?: last)).filter { it !in have })
}

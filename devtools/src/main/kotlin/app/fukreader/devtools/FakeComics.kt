package app.fukreader.devtools

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/** The two questions the app asks the Grand Comics Database, answered from a short list. */
class FakeComics : AutoCloseable {
    class Series(val id: Int, val name: String, val began: Int, val ended: Int?, val count: Int, val publisher: String = "Marvel", val country: String = "us", val format: String = "limited series", val numbers: List<String> = (1..count).map { "$it" })
    @Volatile var series = emptyList<Series>()
    @Volatile var refuse: Pair<Int, Int>? = null // status, Retry-After
    val asked = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }; asked += ex.requestURI.path + "?" + q.filterKeys { it in listOf("name", "publisher", "year_began", "series", "page") }
            val page = q["page"]?.toInt() ?: 1; val size = q["page_size"]?.toInt() ?: 50
            fun json(s: Series) = """{"id":${s.id},"name":"${s.name}","year_began":${s.began},"year_ended":${s.ended},"country":"${s.country}","language":"en","publisher":{"id":${s.publisher.hashCode() and 0xffff},"name":"${s.publisher}"},"publishing_format":"${s.format}","issue_count":${s.count}}"""
            val one = Regex("/series/(\\d+)/$").find(ex.requestURI.path)?.let { m -> json(series.first { "${it.id}" == m.groupValues[1] }) }
            val all = if ("/issues/" in ex.requestURI.path) series.first { "${it.id}" == q["series"] }.numbers.map { """{"id":1,"number":"$it"}""" }
            else series.filter { s -> (q["name"]?.let { s.name.contains(it, true) } ?: true) && (q["publisher"]?.let { it == "${s.publisher.hashCode() and 0xffff}" } ?: true) && (q["year_began"]?.let { it == "${s.began}" } ?: true) }.map(::json)
            val no = refuse ?: (400 to 0).takeIf { one == null && "/series/" in ex.requestURI.path && q["publication_type"]?.toIntOrNull() == null } // as the real one does
             val b = (one ?: """{"count":${all.size},"next":${if (page * size < all.size) "\"x\"" else "null"},"results":[${all.drop((page - 1) * size).take(size).joinToString(",")}]}""").encodeToByteArray()
            if (no != null) { ex.responseHeaders["Retry-After"] = "${no.second}"; ex.sendResponseHeaders(no.first, -1) } else { ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b) }
            ex.close()
        }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}/api/v2"
    override fun close() = server.stop(0)
}

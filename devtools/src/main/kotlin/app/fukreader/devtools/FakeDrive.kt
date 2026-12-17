package app.fukreader.devtools

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A local stand-in for the parts of the Google Drive v3 API the app uses.
 * Same URLs and JSON, plus knobs for latency, bandwidth and failures.
 */
class FakeDrive(port: Int = 0) : AutoCloseable {
    class Node(
        val id: String, var name: String, val folder: Boolean, var parent: String?,
        val file: File? = null, var bytes: ByteArray? = null, val appData: Boolean = false,
        var modified: Instant = Instant.now(), val created: Instant = Instant.now(),
    ) {
        val size: Long get() = bytes?.size?.toLong() ?: file?.length() ?: 0
        // Cheap but content-sensitive enough for a simulator.
        val md5: String get() = md5("$id:$size:${modified.toEpochMilli()}")
    }

    @Volatile var latencyMs = 0L
    /** Shared by all connections, like a real downlink. 0 = unlimited. */
    @Volatile var bytesPerSecond = 0L
    /** The next N requests fail with this status. */
    val failNext = AtomicInteger(0)
    @Volatile var failStatus = 429
    /** The next N media responses are cut off half way. */
    val dropNext = AtomicInteger(0)
    @Volatile var acceptedToken: String? = null

    val bytesServed = AtomicLong()
    val requests = AtomicInteger()
    val ranges = CopyOnWriteArrayList<LongRange>()
    val active = AtomicInteger()
    val maxActive = AtomicInteger()

    private val nodes = LinkedHashMap<String, Node>()
    private val changes = ArrayList<Pair<String, Boolean>>() // id, removed
    private var clock = 0L // ns at which the simulated link is free again
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    private val pool = Executors.newCachedThreadPool { Thread(it, "fake-drive").apply { isDaemon = true } }

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        nodes["root"] = Node("root", "My Drive", true, null)
        server.executor = pool
        server.createContext("/") { ex ->
            val n = active.incrementAndGet()
            maxActive.accumulateAndGet(n, ::maxOf)
            try { handle(ex) } catch (_: java.io.IOException) { /* client hung up */ }
            catch (t: Throwable) { t.printStackTrace(); runCatching { ex.sendResponseHeaders(500, -1) } }
            finally { active.decrementAndGet(); ex.close() }
        }
        server.start()
    }

    override fun close() { server.stop(0); pool.shutdownNow() }

    // ---- content ----

    @Synchronized fun folder(name: String, parent: String = "root"): String {
        val id = "fld_" + md5("$parent/$name").take(16)
        nodes[id] = Node(id, name, true, parent); changes += id to false
        return id
    }

    @Synchronized fun file(name: String, parent: String, file: File? = null, bytes: ByteArray? = null): String {
        val id = "fil_" + md5("$parent/$name").take(16)
        val time = file?.let { Instant.ofEpochMilli(it.lastModified()) } ?: Instant.now()
        nodes[id] = Node(id, name, false, parent, file, bytes, created = time, modified = time)
        changes += id to false
        return id
    }

    @Synchronized fun replace(id: String, bytes: ByteArray) {
        nodes.getValue(id).apply { this.bytes = bytes; modified = Instant.now().plusMillis(changes.size.toLong()) }
        changes += id to false
    }

    @Synchronized fun remove(id: String) { nodes.remove(id); changes += id to true }

    /** Mirrors a directory tree into "My Drive". */
    fun mirror(dir: File, parent: String = "root") {
        dir.listFiles().orEmpty().sortedBy { it.name }.filter { !it.name.startsWith(".") }.forEach {
            if (it.isDirectory) mirror(it, folder(it.name, parent)) else file(it.name, parent, it)
        }
    }

    fun resetStats() { bytesServed.set(0); requests.set(0); ranges.clear(); maxActive.set(0) }

    // ---- protocol ----

    private fun handle(ex: HttpExchange) {
        requests.incrementAndGet()
        if (ex.requestURI.path.startsWith("/oauth/")) return oauth(ex)
        if (latencyMs > 0) Thread.sleep(latencyMs)
        if (failNext.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
            return json(ex, """{"error":{"code":$failStatus,"errors":[{"reason":"rateLimitExceeded"}]}}""", failStatus)
        }
        acceptedToken?.let {
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer $it") return json(ex, """{"error":{"code":401}}""", 401)
        }
        val path = ex.requestURI.path
        val q = query(ex)
        when {
            path == "/drive/v3/about" -> json(ex, """{"user":{"displayName":"Nova Reader","emailAddress":"nova@example.test"}}""")
            path == "/drive/v3/files" -> list(ex, q)
            path == "/drive/v3/changes/startPageToken" -> json(ex, """{"startPageToken":"${synchronized(this) { changes.size }}"}""")
            path == "/drive/v3/changes" -> changes(ex, q)
            path.startsWith("/drive/v3/files/") -> {
                val node = synchronized(this) { nodes[path.substringAfterLast('/')] }
                when {
                    node == null -> json(ex, """{"error":{"code":404}}""", 404)
                    q["alt"] == "media" -> media(ex, node)
                    else -> json(ex, node.json())
                }
            }
            path.startsWith("/upload/drive/v3/files") -> upload(ex, path)
            else -> json(ex, """{"error":{"code":404}}""", 404)
        }
    }

    // ---- a pocket-size Google sign-in ----

    private var challenge = ""
    private var refreshToken = ""
    @Volatile var grantedScope: String? = null

    private fun oauth(ex: HttpExchange) {
        val form = ex.requestBody.readBytes().decodeToString().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        when (ex.requestURI.path) {
            "/oauth/auth" -> {
                val q = query(ex); challenge = q.getValue("code_challenge"); if (grantedScope == null) grantedScope = q["scope"]
                ex.responseHeaders["Location"] = "${q["redirect_uri"]}/?state=${q["state"]}&code=c0de"; ex.sendResponseHeaders(302, -1)
            }
            "/oauth/token" -> if (form["grant_type"] == "authorization_code") {
                val ok = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(form.getValue("code_verifier").encodeToByteArray())) == challenge
                if (!ok) return json(ex, """{"error":"invalid_grant"}""", 400)
                refreshToken = "refresh-" + System.nanoTime(); acceptedToken = "access-1"
                json(ex, """{"access_token":"access-1","refresh_token":"$refreshToken","expires_in":3600,"scope":"$grantedScope"}""")
            } else if (form["refresh_token"] != refreshToken) json(ex, """{"error":"invalid_grant"}""", 400)
            else { acceptedToken = "access-" + System.nanoTime(); json(ex, """{"access_token":"$acceptedToken","expires_in":3600}""") }
            "/oauth/revoke" -> { refreshToken = ""; json(ex, "{}") }
        }
    }

    /** As if the person withdrew access in their Google account. */
    fun withdraw() { refreshToken = ""; acceptedToken = "none" }

    private fun list(ex: HttpExchange, q: Map<String, String>) {
        val all = synchronized(this) {
            if (q["spaces"] == "appDataFolder") nodes.values.filter { it.appData }
            else {
                val query = q["q"].orEmpty()
                val parents = Regex("'([^']+)' in parents").findAll(query).map { it.groupValues[1] }.toSet()
                nodes.values.filter { !it.appData && it.parent in parents }
                    .filter { "mimeType = '$FOLDER'" !in query || it.folder || "name contains" in query }
            }
        }
        val size = q["pageSize"]?.toInt() ?: 100
        val from = q["pageToken"]?.toInt() ?: 0
        val next = if (from + size < all.size) """"nextPageToken":"${from + size}",""" else ""
        json(ex, """{$next"files":[${all.drop(from).take(size).joinToString(",") { it.json() }}]}""")
    }

    private fun changes(ex: HttpExchange, q: Map<String, String>) {
        val from = q.getValue("pageToken").toInt()
        val (list, end) = synchronized(this) { changes.drop(from) to changes.size }
        val body = list.joinToString(",") { (id, removed) ->
            val node = synchronized(this) { nodes[id] }
            if (removed || node == null) """{"fileId":"$id","removed":true}""" else """{"fileId":"$id","removed":false,"file":${node.json()}}"""
        }
        json(ex, """{"newStartPageToken":"$end","changes":[$body]}""")
    }

    private fun media(ex: HttpExchange, node: Node) {
        val total = node.size
        val m = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
        val from = m?.groupValues?.get(1)?.toLong() ?: 0
        val to = m?.groupValues?.get(2)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
        if (from > to && total > 0) { ex.responseHeaders["Content-Range"] = "bytes */$total"; return ex.sendResponseHeaders(416, -1) }
        ranges += from..to
        val length = to - from + 1
        if (m != null) ex.responseHeaders["Content-Range"] = "bytes $from-$to/$total"
        ex.sendResponseHeaders(if (m != null) 206 else 200, if (length == 0L) -1 else length)
        val cutAt = if (dropNext.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) length / 2 else Long.MAX_VALUE
        val buf = ByteArray(16 * 1024)
        var sent = 0L
        val raf = node.file?.takeIf { node.bytes == null }?.let { RandomAccessFile(it, "r").apply { seek(from) } }
        try {
            while (sent < length) {
                if (sent >= cutAt) throw java.io.IOException("simulated drop")
                val n = minOf(buf.size.toLong(), length - sent).toInt()
                if (raf != null) raf.readFully(buf, 0, n) else node.bytes!!.copyInto(buf, 0, (from + sent).toInt(), (from + sent).toInt() + n)
                throttle(n)
                ex.responseBody.write(buf, 0, n)
                sent += n; bytesServed.addAndGet(n.toLong())
            }
        } finally { raf?.close() }
    }

    private fun throttle(n: Int) {
        val rate = bytesPerSecond; if (rate <= 0) return
        val wait = synchronized(ranges) {
            val now = System.nanoTime()
            clock = maxOf(clock, now) + n * 1_000_000_000L / rate
            clock - now
        }
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
    }

    private fun upload(ex: HttpExchange, path: String) {
        val body = ex.requestBody.readBytes()
        val id = path.substringAfter("/files", "").trim('/')
        val node = if (id.isEmpty()) {
            // multipart/related: JSON metadata part, then the content part
            val text = body.decodeToString()
            val name = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").find(text)!!.groupValues[1]
            val boundary = text.lineSequence().first().trim()
            val content = text.split(boundary)[2].substringAfter("\r\n\r\n").trimEnd('\r', '\n')
            Node("app_" + md5(name + System.nanoTime()).take(16), name, false, "appDataFolder", bytes = content.encodeToByteArray(), appData = true)
                .also { synchronized(this) { nodes[it.id] = it } }
        } else synchronized(this) { nodes[id] }?.also { it.bytes = body; it.modified = Instant.now() }
            ?: return json(ex, """{"error":{"code":404}}""", 404)
        json(ex, node.json())
    }

    private fun Node.json() = buildString {
        append("""{"id":"$id","name":"${name.replace("\\", "\\\\").replace("\"", "\\\"")}",""")
        append(""""mimeType":"${if (folder) FOLDER else "application/octet-stream"}","trashed":false,""")
        if (!folder) append(""""size":"$size","md5Checksum":"$md5",""")
        append(""""parents":["$parent"],"modifiedTime":"$modified","createdTime":"$created"}""")
    }

    private fun json(ex: HttpExchange, body: String, status: Int = 200) {
        ex.requestBody.readBytes()
        val bytes = body.encodeToByteArray()
        ex.responseHeaders["Content-Type"] = "application/json; charset=UTF-8"
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.write(bytes)
    }

    private fun query(ex: HttpExchange) = ex.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
        .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}

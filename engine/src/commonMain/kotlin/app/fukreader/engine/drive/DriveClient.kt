package app.fukreader.engine.drive

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import app.fukreader.engine.archive.ByteSource
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** Supplies OAuth access tokens. Implementations refresh and cache them. */
interface TokenProvider {
    /** @param stale a token the server just rejected, so it must not be returned again. */
    suspend fun token(stale: String? = null): String
}

class SignInRequired(message: String = "Google Drive needs you to sign in again") : Exception(message)
class DriveError(val status: Int, message: String) : Exception(message)
class Offline(cause: Throwable) : Exception("No connection to Google Drive", cause)

@Serializable
data class DriveFile(
    val id: String, val name: String = "", val mimeType: String = "", val size: Long = 0, val md5Checksum: String? = null,
    val parents: List<String> = emptyList(), val modifiedTime: String? = null, val createdTime: String? = null, val trashed: Boolean = false,
) {
    val isFolder get() = mimeType == FOLDER_TYPE
    val isComic get() = !isFolder && app.fukreader.engine.archive.isComicFile(name)
    companion object { const val FOLDER_TYPE = "application/vnd.google-apps.folder" }
}

@Serializable data class DriveChange(val fileId: String? = null, val removed: Boolean = false, val file: DriveFile? = null)
@Serializable data class DriveUser(val displayName: String = "", val emailAddress: String = "")

@Serializable private data class FileList(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null)
@Serializable private data class ChangeList(val changes: List<DriveChange> = emptyList(), val nextPageToken: String? = null, val newStartPageToken: String? = null)
@Serializable private data class StartToken(val startPageToken: String)
@Serializable private data class About(val user: DriveUser)

class DriveClient(
    private val http: HttpClient,
    private val tokens: TokenProvider,
    private val gate: RequestGate = RequestGate(),
    private val baseUrl: String = "https://www.googleapis.com",
    private val firstBackoffMs: Long = 500,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun user(): DriveUser = json.decodeFromString<About>(text("/drive/v3/about") { parameter("fields", "user(displayName,emailAddress)") }).user

    /** Everything directly inside the given folders. */
    suspend fun children(folders: List<String>, foldersOnly: Boolean = false, priority: Priority = Priority.NEXT): List<DriveFile> {
        val out = ArrayList<DriveFile>()
        for (batch in folders.chunked(20)) {
            val parents = batch.joinToString(" or ") { "'$it' in parents" }
            val type = if (foldersOnly) " and mimeType = '${DriveFile.FOLDER_TYPE}'" else ""
            var page: String? = null
            do {
                val list = json.decodeFromString<FileList>(text("/drive/v3/files", priority) {
                    parameter("q", "($parents) and trashed = false$type")
                    parameter("fields", "nextPageToken,files($FILE_FIELDS)")
                    parameter("pageSize", 1000)
                    parameter("supportsAllDrives", true); parameter("includeItemsFromAllDrives", true)
                    page?.let { parameter("pageToken", it) }
                })
                out += list.files; page = list.nextPageToken
            } while (page != null)
        }
        return out
    }

    suspend fun startToken(): String = json.decodeFromString<StartToken>(text("/drive/v3/changes/startPageToken") { parameter("supportsAllDrives", true) }).startPageToken

    /** Changes since [token], with the token for next time. */
    suspend fun changes(token: String): Pair<List<DriveChange>, String> {
        val out = ArrayList<DriveChange>(); var at = token
        while (true) {
            val list = json.decodeFromString<ChangeList>(text("/drive/v3/changes") {
                parameter("pageToken", at); parameter("pageSize", 1000); parameter("includeRemoved", true)
                parameter("supportsAllDrives", true); parameter("includeItemsFromAllDrives", true)
                parameter("fields", "nextPageToken,newStartPageToken,changes(fileId,removed,file($FILE_FIELDS))")
            })
            out += list.changes
            at = list.nextPageToken ?: return out to (list.newStartPageToken ?: at)
        }
    }

    fun source(fileId: String, size: Long): ByteSource = object : ByteSource {
        override val size = size
        override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) =
            if (priority == Priority.VISIBLE && length >= 2 * PART) inParts(fileId, offset, length, sink) else download(fileId, offset, length, priority, sink)
    }

    /** Puts covers and downloads on hold while [block] runs. */
    suspend fun <T> urgently(block: suspend () -> T): T = gate.urgently(block)

    /** For a page somebody is waiting for. A new connection starts slowly, so several parts side by side arrive much sooner than one whole. */
    private suspend fun inParts(fileId: String, offset: Long, length: Long, sink: suspend (ByteArray, Int) -> Unit) = gate.run(Priority.VISIBLE) {
        coroutineScope {
            val parts = (length / PART).coerceIn(2, 6).toInt()
            (0 until parts).map { k ->
                val from = length * k / parts; val size = (length * (k + 1) / parts - from).toInt()
                async { ByteArray(size).also { all -> var at = 0; download(fileId, offset + from, size.toLong(), Priority.OPEN) { b, n -> b.copyInto(all, at, 0, n); at += n } } }
            }.forEach { val b = it.await(); sink(b, b.size) }
        }
    }

    /** Ranged download. After a dropped connection it continues from the last byte received. */
    suspend fun download(fileId: String, offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) {
        var done = 0L
        val buf = ByteArray(32 * 1024)
        attempt(priority, progress = { done }, configure = {
            url("$baseUrl/drive/v3/files/$fileId"); parameter("alt", "media"); parameter("supportsAllDrives", true)
            header("Range", "bytes=${offset + done}-${offset + length - 1}")
        }) { response ->
            val body = response.bodyAsChannel()
            // A server may ignore Range and answer 200 with the whole file.
            var skip = if (response.status.value == 200) offset + done else 0L
            while (done < length) {
                if (priority >= Priority.THUMBNAIL && priority != Priority.PEEK && priority != Priority.INDEX && gate.pressed) throw MakeWay()
                val n = body.readAvailable(buf, 0, buf.size)
                if (n == -1) throw ConnectionLost()
                val drop = minOf(skip, n.toLong()).toInt(); skip -= drop
                val use = minOf((n - drop).toLong(), length - done).toInt()
                if (use > 0) {
                    if (drop > 0) buf.copyInto(buf, 0, drop, drop + use)
                    sink(buf, use); done += use
                }
            }
        }
    }

    // ---- the app's private folder, used only for reading positions ----

    suspend fun appFiles(): List<DriveFile> = json.decodeFromString<FileList>(text("/drive/v3/files", Priority.BACKGROUND) {
        parameter("spaces", "appDataFolder"); parameter("pageSize", 100); parameter("fields", "files($FILE_FIELDS)")
    }).files

    suspend fun appFileText(id: String): String = text("/drive/v3/files/$id", Priority.BACKGROUND) { parameter("alt", "media") }

    suspend fun createAppFile(name: String, content: String): DriveFile {
        val b = "fukreader-part"
        val body = "--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{\"name\":\"$name\",\"parents\":[\"appDataFolder\"]}" +
            "\r\n--$b\r\nContent-Type: application/json\r\n\r\n$content\r\n--$b--"
        return json.decodeFromString(text("/upload/drive/v3/files", Priority.BACKGROUND) {
            method = HttpMethod.Post; parameter("uploadType", "multipart"); parameter("fields", FILE_FIELDS)
            setBody(ByteArrayContent(body.encodeToByteArray(), ContentType.parse("multipart/related; boundary=$b")))
        })
    }

    suspend fun updateAppFile(id: String, content: String) {
        text("/upload/drive/v3/files/$id", Priority.BACKGROUND) {
            method = HttpMethod.Patch; parameter("uploadType", "media")
            setBody(ByteArrayContent(content.encodeToByteArray(), ContentType.Application.Json))
        }
    }

    // ---- plumbing ----

    private suspend fun text(path: String, priority: Priority = Priority.NEXT, configure: HttpRequestBuilder.() -> Unit): String {
        var out = ""
        attempt(priority, configure = { url("$baseUrl$path"); configure() }) { out = it.bodyAsBytes().decodeToString() }
        return out
    }

    private class ConnectionLost : Exception()
    private class Retry(val waitMs: Long?) : Exception()

    private suspend fun attempt(
        priority: Priority, progress: () -> Long = { 0 }, configure: HttpRequestBuilder.() -> Unit, use: suspend (HttpResponse) -> Unit,
    ) {
        var failures = 0; var rejected: String? = null; var last = 0L
        while (true) {
            try {
                return gate.run(priority) {
                    val token = tokens.token(rejected)
                    http.prepareRequest { configure(); header("Authorization", "Bearer $token") }.execute { r ->
                        val s = r.status.value
                        when {
                            s in 200..299 -> use(r)
                            s == 401 -> { if (rejected != null) throw SignInRequired(); rejected = token; throw Retry(0) }
                            s == 429 || s >= 500 || (s == 403 && "ateLimitExceeded" in r.bodyAsText()) -> throw Retry(r.headers["Retry-After"]?.toLongOrNull()?.times(1000))
                            s == 404 -> throw DriveError(404, "This file is no longer in Google Drive")
                            else -> throw DriveError(s, "Google Drive answered with error $s")
                        }
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // ours: stop. Otherwise a timeout inside the client: retry.
                last = backoff(e, ++failures, progress, last, null)
            } catch (e: Retry) {
                if (e.waitMs == 0L) continue
                last = backoff(DriveError(429, "Google Drive is busy. Try again in a minute."), ++failures, progress, last, e.waitMs)
            } catch (_: MakeWay) { // queue again behind the page, and go on from the last byte
            } catch (e: DriveError) { throw e } catch (e: SignInRequired) { throw e } catch (e: app.fukreader.engine.archive.Enough) { throw e }
            catch (e: Exception) {
                if (e is SinkFailure) throw e.cause!!
                val moved = progress() > last
                if (moved) failures = 0 // still getting somewhere
                last = backoff(Offline(e), ++failures, progress, last, null)
            }
        }
    }

    private suspend fun backoff(error: Exception, failures: Int, progress: () -> Long, last: Long, wait: Long?): Long {
        if (failures >= MAX_TRIES) throw if (error is CancellationException) Offline(error) else error
        delay(wait ?: ((firstBackoffMs shl (failures - 1)) + Random.nextLong(firstBackoffMs)))
        return maxOf(last, progress())
    }

    private companion object {
        const val MAX_TRIES = 5
        const val PART = 300L * 1024
        const val FILE_FIELDS = "id,name,mimeType,size,md5Checksum,parents,modifiedTime,createdTime,trashed"
    }
}

private class MakeWay : Exception()

/** Wraps errors raised while consuming bytes (full disk, damaged page), which retrying can't fix. */
internal class SinkFailure(cause: Throwable) : Exception(cause)

package app.fukreader.engine

import app.fukreader.engine.drive.Offline
import app.fukreader.engine.drive.SignInRequired
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.parameters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Keeps the long-lived sign-in. */
interface SecretStore { fun read(): String?; fun write(secret: String?) }

val DRIVE_SCOPES = listOf("https://www.googleapis.com/auth/drive.readonly", "https://www.googleapis.com/auth/drive.appdata")

/**
 * Google sign-in for installed apps: the system browser, PKCE, and a one-time listener on 127.0.0.1.
 * The app never sees the password, and only the refresh token is stored.
 */
class GoogleDesktopAuth(
    private val clientId: String, private val clientSecret: String, private val http: HttpClient, private val secrets: SecretStore,
    private val openBrowser: (String) -> Unit,
    private val authUrl: String = "https://accounts.google.com/o/oauth2/v2/auth", private val tokenUrl: String = "https://oauth2.googleapis.com/token",
    private val revokeUrl: String = "https://oauth2.googleapis.com/revoke",
) : DriveAuth {
    @Serializable private data class Tokens(val access_token: String? = null, val refresh_token: String? = null, val expires_in: Long = 3600, val scope: String = "", val error: String? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var refresh: String? = if (clientId.isBlank()) null else secrets.read()
    private var access: String? = null
    private var expires = 0L

    override val configured = clientId.isNotBlank()
    override val signedIn = MutableStateFlow(refresh != null)

    override suspend fun signIn() {
        val random = SecureRandom(); fun token(n: Int) = ByteArray(n).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val verifier = token(48); val state = token(16)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
        val answer = CompletableDeferred<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val ours = q["state"] == state && ("code" in q || "error" in q)
            val page = if (ours) DONE.encodeToByteArray() else ByteArray(0)
            ex.responseHeaders["Content-Type"] = "text/html; charset=utf-8"
            ex.sendResponseHeaders(if (ours) 200 else 404, if (page.isEmpty()) -1 else page.size.toLong()); if (page.isNotEmpty()) ex.responseBody.write(page); ex.close()
            if (ours) q["code"]?.let { answer.complete(it) } ?: answer.completeExceptionally(SignInCancelled())
        }
        server.start()
        try {
            val redirect = "http://127.0.0.1:${server.address.port}"
            val query = mapOf(
                "client_id" to clientId, "redirect_uri" to redirect, "response_type" to "code", "scope" to DRIVE_SCOPES.joinToString(" "), "state" to state,
                "code_challenge" to challenge, "code_challenge_method" to "S256", "access_type" to "offline", "prompt" to "consent",
            ).entries.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }
            openBrowser("$authUrl?$query")
            val code = try { withTimeout(5 * 60_000) { answer.await() } } catch (_: TimeoutCancellationException) { throw SignInCancelled() }
            val t = post(mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier))
            if (t.access_token == null || t.refresh_token == null) throw Exception("Google didn't complete the sign-in. Please try again.")
            // Google lets people untick individual permissions.
            if (DRIVE_SCOPES[0] !in t.scope.split(' ')) throw Exception("The app needs permission to see your Drive files. Connect again and leave the Drive box ticked.")
            lock.withLock { secrets.write(t.refresh_token); refresh = t.refresh_token; keep(t) }
            signedIn.value = true
        } finally { server.stop(1) }
    }

    override suspend fun token(stale: String?): String = lock.withLock {
        access?.takeIf { it != stale && System.currentTimeMillis() < expires }?.let { return it }
        val r = refresh ?: throw SignInRequired()
        val t = post(mapOf("grant_type" to "refresh_token", "refresh_token" to r))
        if (t.error == "invalid_grant") { // withdrawn in the Google account, or expired
            secrets.write(null); refresh = null; access = null; signedIn.value = false; throw SignInRequired()
        }
        keep(t); access ?: throw Offline(IOException("No token: ${t.error}"))
    }

    override suspend fun signOut() = lock.withLock {
        refresh?.let { r -> runCatching { http.submitForm(revokeUrl, parameters { append("token", r) }) } }
        secrets.write(null); refresh = null; access = null; signedIn.value = false
    }

    private fun keep(t: Tokens) { access = t.access_token; expires = System.currentTimeMillis() + (t.expires_in - 120) * 1000 }

    private suspend fun post(fields: Map<String, String>): Tokens = try {
        json.decodeFromString(http.submitForm(tokenUrl, parameters {
            append("client_id", clientId); append("client_secret", clientSecret); fields.forEach { (k, v) -> append(k, v) }
        }).bodyAsText())
    } catch (e: IOException) { throw Offline(e) }

    private companion object {
        const val DONE = """<!doctype html><meta charset="utf-8"><title>FU#K READER</title><body style="margin:0;height:100vh;display:grid;place-items:center;background:#0D0D0F;color:#F4F1EA;font:600 18px system-ui"><div style="text-align:center"><div style="font-size:34px;font-weight:900;margin-bottom:10px">You're connected.</div>Close this tab and go back to FU#K READER.</div>"""
    }
}

/** Stores the sign-in in the macOS Keychain. The secret goes through stdin, never the command line. */
class Keychain(private val service: String, private val account: String = "google-drive") : SecretStore {
    override fun read(): String? = run(listOf("security", "find-generic-password", "-s", service, "-a", account, "-w"), null)
    override fun write(secret: String?) {
        if (secret == null) run(listOf("security", "delete-generic-password", "-s", service, "-a", account), null)
        else { require(secret.none { it == '"' || it == '\\' || it.isWhitespace() }); run(listOf("security", "-i"), "add-generic-password -U -s \"$service\" -a \"$account\" -w \"$secret\"\n") }
    }

    private fun run(command: List<String>, input: String?): String? = runCatching {
        val p = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        p.outputStream.use { if (input != null) it.write(input.encodeToByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out.ifEmpty { null } else null
    }.getOrNull()
}

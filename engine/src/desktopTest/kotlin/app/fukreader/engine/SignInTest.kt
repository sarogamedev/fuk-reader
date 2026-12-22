package app.fukreader.engine

import app.fukreader.devtools.FakeDrive
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.SignInRequired
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SignInTest {
    private class Memory(var s: String? = null) : SecretStore { override fun read() = s; override fun write(secret: String?) { s = secret } }

    @Test fun wholeFlow() = runBlocking {
        FakeDrive().use { g ->
            val http = driveHttp(); val memory = Memory()
            fun auth() = GoogleDesktopAuth("id", "s", http, memory, { url -> thread { URI(url).toURL().openStream().readBytes() } }, g.url + "/oauth/auth", g.url + "/oauth/token", g.url + "/oauth/revoke")
            val a = auth(); assertTrue(!a.signedIn.value); a.signIn(); assertTrue(a.signedIn.value)
            assertEquals("Nova Reader", DriveClient(http, a, baseUrl = g.url).user().displayName)
            // A later launch, with an access token that expires early.
            val b = auth(); assertTrue(b.signedIn.value); val drive = DriveClient(http, b, baseUrl = g.url); drive.user(); g.acceptedToken = "expired"; drive.user()
            g.withdraw(); assertFailsWith<SignInRequired> { drive.user() }; assertTrue(!b.signedIn.value); assertEquals(null, memory.s)
            // Drive box left unticked.
            g.grantedScope = DRIVE_SCOPES[1]; assertTrue("leave the Drive box ticked" in assertFailsWith<Exception> { auth().signIn() }.message!!); http.close()
        }
    }

    @Test fun secretStore() {
        val k = if (onWindows) WindowsVault(File(Files.createTempDirectory("vault").toFile(), "key")) else Keychain("app.fukreader.test"); k.write("1//abc-DEF_123"); assertEquals("1//abc-DEF_123", k.read()); k.write("second"); assertEquals("second", k.read()); k.write(null); assertEquals(null, k.read())
    }
}

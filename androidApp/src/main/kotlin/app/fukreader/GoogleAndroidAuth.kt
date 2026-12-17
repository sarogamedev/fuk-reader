package app.fukreader

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.fukreader.engine.DriveAuth
import app.fukreader.engine.SignInCancelled
import app.fukreader.engine.drive.Offline
import app.fukreader.engine.drive.SignInRequired
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/**
 * Sign-in through Google Play services, which holds the account and refreshes tokens itself.
 * Google recognises the app by its package name and signing key, so there is no client ID in the code.
 */
class GoogleAndroidAuth(private val context: Context) : DriveAuth {
    private val prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
    private val client = Identity.getAuthorizationClient(context)
    private val scopes = listOf(Scope("https://www.googleapis.com/auth/drive.readonly"), Scope("https://www.googleapis.com/auth/drive.appdata"))
    private val request get() = AuthorizationRequest.builder().setRequestedScopes(scopes).build()
    private val lock = Mutex()
    private var access: String? = null
    private var fetched = 0L

    /** Shows Google's own screen. Set by the activity while it is open. */
    var show: (suspend (PendingIntent) -> Pair<Int, Intent?>)? = null

    override val configured = true
    override val signedIn = MutableStateFlow(prefs.getBoolean("in", false))

    override suspend fun signIn() {
        var result = call { client.authorize(request).await() }
        if (result.hasResolution()) {
            val (code, data) = (show ?: throw SignInCancelled())(result.pendingIntent!!)
            if (code != Activity.RESULT_OK || data == null) throw SignInCancelled()
            result = call { client.getAuthorizationResultFromIntent(data) }
        }
        if (scopes[0].scopeUri !in result.grantedScopes) throw Exception("The app needs permission to see your Drive files. Connect again and leave the Drive box ticked.")
        keep(result); set(true)
    }

    override suspend fun token(stale: String?): String = lock.withLock {
        // Tokens last an hour; Play services hands out a fresh one when asked.
        access?.takeIf { it != stale && System.currentTimeMillis() - fetched < 45 * 60_000 }?.let { return it }
        if (stale != null) runCatching { client.clearToken(ClearTokenRequest.builder().setToken(stale).build()).await() }
        val result = call { client.authorize(request).await() }
        if (result.hasResolution()) { set(false); throw SignInRequired() }
        keep(result); access ?: throw SignInRequired()
    }

    override suspend fun signOut() { access?.let { runCatching { client.clearToken(ClearTokenRequest.builder().setToken(it).build()).await() } }; access = null; set(false) }

    private fun keep(r: AuthorizationResult) { access = r.accessToken; fetched = System.currentTimeMillis() }
    private fun set(on: Boolean) { prefs.edit().putBoolean("in", on).apply(); signedIn.value = on }

    private inline fun <T> call(block: () -> T): T = try { block() } catch (e: ApiException) {
        throw when (e.statusCode) {
            CommonStatusCodes.CANCELED -> SignInCancelled()
            CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> Offline(e)
            CommonStatusCodes.DEVELOPER_ERROR -> Exception("Google doesn't know this build of the app yet. Add its signing key as described in docs/GOOGLE_SETUP.md.")
            else -> Exception("Google sign-in didn't work (code ${e.statusCode}). Please try again.")
        }
    }
}

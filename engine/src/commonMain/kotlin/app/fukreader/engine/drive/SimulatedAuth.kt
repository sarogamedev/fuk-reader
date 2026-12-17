package app.fukreader.engine.drive

import app.fukreader.engine.DriveAuth
import kotlinx.coroutines.flow.MutableStateFlow

/** Sign-in for the simulated Drive in devtools. Never used against Google. */
class SimulatedAuth(signedIn: Boolean = false) : DriveAuth {
    override val configured = true
    override val signedIn = MutableStateFlow(signedIn)
    override suspend fun signIn() { signedIn.value = true }
    override suspend fun signOut() { signedIn.value = false }
    override suspend fun token(stale: String?) = "simulated"
}

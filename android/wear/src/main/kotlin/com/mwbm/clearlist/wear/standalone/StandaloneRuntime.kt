package com.mwbm.clearlist.wear.standalone

import android.content.Context
import com.mwbm.clearlist.wear.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * A standalone watch's pieces together (docs/widgets/DESIGN.md W42, §8.6): its sign-in, its server client and the [StandaloneWatchPhone] the
 * watch's session talks to. Made only when the build's switch ([BuildConfig.WATCH_STANDALONE], off) is on, no phone has ClearList and the
 * person chose "Use Without a Phone" ([WatchModes.resolve]); otherwise nothing of it exists and the watch is as it always was.
 */
class StandaloneRuntime(
    val auth: WearAuth,
    val client: WearStandaloneClient,
    val phone: StandaloneWatchPhone,
) {
    private val signed = MutableStateFlow(auth.isSignedIn)

    /** Whether there is a session now. */
    val signedIn: StateFlow<Boolean> = signed.asStateFlow()

    init {
        phone.onSignedOut = { signed.value = false }
    }

    /** "Sign in with Google"; true when it worked, after which the lists are pulled. */
    suspend fun signIn(): Boolean {
        auth.signIn()
        signed.value = true
        phone.refresh()
        return true
    }

    /** Sign Out in Settings: the session is forgotten. */
    fun signOut() {
        auth.signOut()
        signed.value = false
    }

    companion object {
        /** The runtime for this watch, or null when it isn't standalone. */
        fun create(
            context: Context,
            scope: CoroutineScope,
            phoneInstalled: Boolean,
            switchOn: Boolean = BuildConfig.WATCH_STANDALONE,
            choice: WatchModeChoice = WatchModeChoice(context),
        ): StandaloneRuntime? {
            if (WatchModes.resolve(switchOn, phoneInstalled, choice.choseWithoutPhone) != WatchMode.STANDALONE) return null
            val http = UrlConnectionTransport()
            val auth =
                WearAuth(
                    KeystoreSessionVault(File(context.noBackupFilesDir, "watch/session.bin"), AndroidKeystoreBox()),
                    http,
                    CredentialManagerGoogle(context, BuildConfig.GOOGLE_WEB_CLIENT_ID),
                )
            val client = WearStandaloneClient(auth, http)
            val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
            val online = { connectivity?.activeNetwork != null }
            return StandaloneRuntime(auth, client, StandaloneWatchPhone(auth, client, online, scope))
        }
    }
}

package com.mwbm.clearlist.feature.auth

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.GoogleRequest
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryPkceVerifierStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Request
import okio.Buffer
import kotlin.time.Duration

/** Credential Manager and the browser as a test scripts them, recording what they were asked. */
internal class FakeLaunchers(
    var googleResult: GoogleCredentialResult = GoogleCredentialResult.Cancelled,
    var browserOpens: Boolean = true,
) : SignInLaunchers {
    val googleRequests = mutableListOf<GoogleRequest>()
    val pages = mutableListOf<Pair<String, Boolean>>()

    override suspend fun google(
        context: Context,
        request: GoogleRequest,
    ): GoogleCredentialResult {
        googleRequests += request
        return googleResult
    }

    override fun browser(
        context: Context,
        url: String,
        darkMode: Boolean,
    ): Boolean {
        pages += url to darkMode
        return browserOpens
    }
}

/** Supabase answering at once: a session for any token request, success for anything else; [refuse] refuses sign-in. */
internal class ImmediateProject : HttpTransport {
    val sent = mutableListOf<Pair<String, String>>()
    var refuse: String? = null

    override suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse {
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        sent += "${request.method} ${request.url.encodedPath}?${request.url.encodedQuery.orEmpty()}" to body
        if (request.url.encodedPath != "/auth/v1/token") return HttpResponse(201, "")
        refuse?.let { return HttpResponse(400, it) }
        return HttpResponse(
            200,
            """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"9f1c6a3e-0000-4000-8000-00000000000b"}}""",
        )
    }
}

/** The app's sign-in flow over [project], on the main thread as the app confines it, for this build's [providers]. */
internal class SignInHarness(
    providers: SignInProviders = CONFIGURED,
) {
    val project = ImmediateProject()
    val settings = InMemoryAppSettings()
    val verifiers = InMemoryPkceVerifierStore()
    private val main = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    val auth = AuthClient(CONFIG, project, InMemorySessionStore(), main)
    val flow = SignInFlow(auth, providers, CONFIG, verifiers, settings, main, makeNonce = { "raw-nonce" })
    val viewModel = SignInViewModel(flow)

    companion object {
        val CONFIG = SupabaseConfig("https://example.invalid", "anon")
        val CONFIGURED = SignInProviders("1234-web.apps.googleusercontent.com", "com.mwbm.clearlist.web")
    }
}

/**
 * The screen as an iPhone 17 Pro shows it: 62 dp at the top and 34 dp at the foot stand in for its status bar and home
 * indicator, so it lines up with docs/ios-reference/components/signin-*.png.
 */
@Composable
internal fun SignInFrame(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        Spacer(Modifier.height(62.dp))
        Column(Modifier.weight(1f)) { content() }
        Spacer(Modifier.height(34.dp))
    }
}

/**
 * Shows [content] in [style], light or [dark], and makes sure its window has drawn it (the design system's
 * `setContentForCapture`, M6b): Robolectric sometimes leaves a Compose window that opens after another undrawn.
 */
internal fun ComposeContentTestRule.showForCapture(
    style: ClearlistStyle,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    var view: View? = null
    setContent {
        view = LocalView.current
        ClearlistTheme(style = style, darkMode = dark) { content() }
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

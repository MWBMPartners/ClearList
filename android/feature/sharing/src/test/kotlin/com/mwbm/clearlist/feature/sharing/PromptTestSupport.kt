package com.mwbm.clearlist.feature.sharing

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
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The name prompt over the real engine and auth client, signed in, on the main thread as the app confines it, against
 * the engine's scripted server (whose profile has no name).
 */
internal class PromptHarness {
    val backend = FakeBackend().apply { displayName = null }
    val prefs = InMemoryPreferenceStore()
    private val main = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    val auth =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> HttpResponse(500, "") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e")),
            main,
        )
    val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), main)
    val prompter = DisplayNamePrompter(auth, engine, prefs, main)
}

/**
 * A screen as an iPhone 17 Pro shows it: 62 dp at the top and 34 dp at the foot stand in for its status bar and home
 * indicator, so it lines up with the docs/ios-reference/components images.
 */
@Composable
internal fun PhoneFrame(content: @Composable () -> Unit) {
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

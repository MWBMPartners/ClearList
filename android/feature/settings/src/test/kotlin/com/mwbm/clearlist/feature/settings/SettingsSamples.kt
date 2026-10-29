package com.mwbm.clearlist.feature.settings

import android.view.View
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle

/** Settings as the iOS style gallery opens it: nobody signed in, every setting at its default. */
internal object SettingsSamples {
    fun opened(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState =
        SettingsState(
            style = AppStyle.fromRaw(style.raw) ?: AppStyle.NATIVE,
            // The references are taken with `-clearlist.colorScheme light|dark`, so Light or Dark is chosen.
            colorScheme = if (dark) AppColorScheme.DARK else AppColorScheme.LIGHT,
        )

    fun aiOn(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState {
        val state = opened(style, dark)
        return state.copy(switches = state.switches + (AiSettings.MASTER to true))
    }

    /** Signed in as Sam, the name saved. */
    fun signedIn(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState = opened(style, dark).copy(account = AccountRows(isSignedIn = true, nameDraft = "Sam", savedName = "Sam"))

    /** The app's version as the iOS references show theirs, so the rows line up (the build number differs). */
    const val VERSION: String = "1.0 (1)"
}

/**
 * The sheet over a screen, drawn in place: 62 dp at the top and 34 dp at the foot stand in for the iPhone 17 Pro's
 * status bar and home indicator, so it lines up with the images in docs/ios-reference/settings.
 */
@Composable
internal fun SettingsFrame(
    state: SettingsState,
    actions: SettingsActions = SettingsActions(),
    page: SettingsPage = SettingsPage.MAIN,
    query: String = "",
    scroll: ScrollState = ScrollState(0),
    currencyList: LazyListState = LazyListState(),
    onDismiss: () -> Unit = {},
) {
    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
            SettingsSheet(
                state,
                actions,
                SettingsSamples.VERSION,
                onDismiss,
                initialPage = page,
                initialQuery = query,
                scroll = scroll,
                currencyList = currencyList,
            )
        }
    }
}

/** Shows [content] in [style], light or [dark], and makes sure its window has drawn it (as the other modules' tests do). */
internal fun ComposeContentTestRule.showSettings(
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

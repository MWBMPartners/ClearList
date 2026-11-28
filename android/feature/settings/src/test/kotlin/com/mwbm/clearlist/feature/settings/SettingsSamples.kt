package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.platform.NotificationAccess
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import java.time.Instant

/**
 * Settings as the iOS style gallery opens it: nobody signed in, every setting at its default, no learned routes or
 * purchase history, and the gallery's five lists (four on Home and Weekend away in the archive).
 */
internal object SettingsSamples {
    fun opened(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState =
        SettingsState(
            style = AppStyle.fromRaw(style.raw) ?: AppStyle.NATIVE,
            // The references are taken with `-clearlist.colorScheme light|dark`, so Light or Dark is chosen.
            colorScheme = if (dark) AppColorScheme.DARK else AppColorScheme.LIGHT,
            data = DataRows(listCount = 5),
        )

    /**
     * tools/ios_gallery_settings_data.patch's Settings (`-ClearlistGallery settings-routes`, `settings-data`): three
     * learned routes, newest first, twelve check-offs and the gallery's five lists.
     */
    fun withData(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState = opened(style, dark).copy(data = DATA)

    /**
     * The same patch's Receipt AI (`-ClearlistGallery settings-receiptai`): 3 of 4 AI scans left, resetting on 1 Nov, and
     * a placeholder key saved (no real key), so "Active" shows.
     */
    fun receiptAi(
        style: ClearlistStyle,
        dark: Boolean,
    ): SettingsState = withData(style, dark).copy(receiptAi = RECEIPT_AI)

    val RECEIPT_AI: ReceiptAiRows =
        ReceiptAiRows(
            balance = ScanBalance(3, 4, Instant.parse("2026-11-01T00:00:00Z")),
            keyDraft = "sk-ant-api03-gallery-placeholder",
            hasSavedKey = true,
        )

    val DATA: DataRows =
        DataRows(
            routes =
                listOf(
                    LearnedRoutes.Row("tesco", "Tesco", 8, 92, LearnedRoutes.Badge.GREEN),
                    LearnedRoutes.Row("sainsbury's", "Sainsbury's", 4, 67, LearnedRoutes.Badge.ORANGE),
                    LearnedRoutes.Row("corner shop", "Corner Shop", 3, 45, LearnedRoutes.Badge.RED),
                ),
            historyCount = 12,
            listCount = 5,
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

    /**
     * tools/ios_gallery_account.patch's Settings (`-ClearlistGallery settings-account`, `settings-account-pending`): the
     * account section as a signed-in account sees it, "Xavier" in the name field (never read from a server, so Save is
     * on), a Google account (an Apple one on iOS), and a deletion pending or not.
     */
    fun account(
        style: ClearlistStyle,
        dark: Boolean,
        pending: Boolean = false,
    ): SettingsState =
        opened(style, dark).copy(
            account = AccountRows(isSignedIn = true, nameDraft = "Xavier", deletionPending = pending),
            alerts = AlertRows(isShown = false),
        )

    /**
     * tools/ios_gallery_alerts.patch's Settings (`-ClearlistGallery settings-alerts`): Shared List Alerts shown though
     * nobody is signed in, as the gallery forces it on, "Items given to me" on and "Items others collect" off.
     */
    fun alerts(
        style: ClearlistStyle,
        dark: Boolean,
        rows: AlertRows = AlertRows(isShown = true, prefs = ListAlertPrefs(itemsGiven = true, itemsCollected = false), loaded = true),
    ): SettingsState = opened(style, dark).copy(alerts = rows)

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
    notificationAccess: NotificationAccess = NotificationAccess.ALLOWED,
    license: CreditsLicense? = null,
    subpages: SettingsSubpages = SettingsSubpages(),
    calendarAccess: Boolean = false,
    leaveRemindersRefused: Boolean = false,
    confirmingDelete: Boolean = false,
    deletingAccount: Boolean = false,
    confirmingBackup: Boolean = false,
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
                notificationAccess = notificationAccess,
                initialLicense = license,
                subpages = subpages,
                calendarAccess = calendarAccess,
                leaveRemindersRefused = leaveRemindersRefused,
                initialConfirmingDelete = confirmingDelete,
                initialDeletingAccount = deletingAccount,
                initialConfirmingBackup = confirmingBackup,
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
    setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { content() } }
}

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"

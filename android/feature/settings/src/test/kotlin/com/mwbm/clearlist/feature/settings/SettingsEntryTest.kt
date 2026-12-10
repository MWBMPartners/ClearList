package com.mwbm.clearlist.feature.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeCalendarEvents
import com.mwbm.clearlist.core.data.FakeListAlertPrefsStore
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.NoPushMessaging
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.ReceiptAiSettings
import com.mwbm.clearlist.core.data.RecordingListAlertsHost
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SuggestionTallyStore
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.data.UnassignedListsBackup
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomHomeCardsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryAnthropicKeyStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.Instant

/**
 * Settings as the app shows it, through its view model: a style chosen restyles the screen at once (the theme reads
 * the same settings, as the app's shell does), and About's rows hand off to other apps with iOS's text and links.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SettingsEntryTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val settings = InMemoryAppSettings()
    private val db: ClearlistDatabase =
        inMemoryClearlistDatabase(ApplicationProvider.getApplicationContext<Context>())

    /** The sheet's view model, cleared before the database closes. */
    private val viewModels = ViewModelStore()

    /** The view models' coroutines: they read the database, on Room's IO thread. */
    private val viewModelJobs = mutableListOf<Job>()

    /**
     * Clearing the view model cancels its reads, but one already running on Room's IO thread runs on until it returns,
     * and its coroutine ends on the main looper. The database closes once every coroutine that can reach it (the view
     * models' and the app scope's) has ended: closed under a read, it fails that read ("connection pool has been
     * closed"), and the test with it.
     */
    @After
    fun tearDown() {
        viewModels.clear()
        scope.cancel()
        val users = viewModelJobs + scope.coroutineContext.job
        waitFor { users.all { it.isCompleted } }
        db.close()
    }

    private fun viewModel(): SettingsViewModel {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(),
                scope,
            )
        val host =
            RecordingListAlertsHost(authenticated = { auth.isAuthenticated }, scope = { auth.accountScope })
        val engine = SharedListSyncEngine(auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), scope)
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, scope)
        val factory =
            viewModelFactory {
                initializer {
                    SettingsViewModel(
                        settings,
                        SettingsAccount(auth, engine, alerts, scope),
                        SharedListAlertsSettings(FakeListAlertPrefsStore(), PushRegistration(NoPushMessaging, alerts) { false }, scope),
                        RoomAisleMemoryStore(db),
                        RoomPurchaseHistoryStore(db),
                        RoomListStore(db),
                        ReceiptAiSettings(ScanAllowance(auth, { throw IOException("offline") }, scope), InMemoryAnthropicKeyStore()),
                        UnassignedListsBackup(auth, RoomListStore(db), {}, scope),
                        TravelDetectionService(FakeCalendarEvents(), RoomHomeCardsStore(db), Instant::now),
                    )
                }
            }
        return ViewModelProvider.create(viewModels, factory)[SettingsViewModel::class].also {
            viewModelJobs += it.viewModelScope.coroutineContext.job
        }
    }

    /** The sheet over a screen themed from the settings, as the app's shell themes everything. */
    private fun show() {
        val vm = viewModel()
        compose.setContent {
            val style by settings.flow(AppSetting.APP_STYLE).collectAsStateWithLifecycle(settings[AppSetting.APP_STYLE])
            ClearlistTheme(style = ClearlistStyle.fromRaw(style.raw), darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    SettingsSheet(vm, onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
    }

    /** Waits for [condition], running the main looper meanwhile: Room's results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun startedActivity(): Intent =
        checkNotNull(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity)

    @Test
    fun `choosing a style stores it and restyles the sheet at once`() {
        show()
        assertEquals(canvas(ClearlistStyle.NATIVE), canvasPixel())
        compose.onNodeWithTag("style-ledger").performClick()
        compose.waitForIdle()
        assertEquals(AppStyle.LEDGER, settings[AppSetting.APP_STYLE])
        compose.onNodeWithTag("style-ledger").assertIsSelected()
        compose.onNodeWithText("Black and white, editorial").assertExists()
        assertEquals(canvas(ClearlistStyle.LEDGER), canvasPixel())
    }

    private fun canvas(style: ClearlistStyle): Int =
        ClearlistTokens
            .of(style, darkMode = false)
            .colors.canvas
            .toArgb()

    /** The sheet's background left of the Account header (12 dp in, 90 dp below the sheet's top). */
    private fun canvasPixel(): Int {
        val image = compose.onRoot().captureToImage()
        val density = compose.activity.resources.displayMetrics.density
        val pixels = IntArray(1)
        image.readPixels(pixels, startX = (12 * density).toInt(), startY = ((62 + 90) * density).toInt(), width = 1, height = 1)
        return pixels.single()
    }

    @Test
    fun `Share ClearList hands iOS's message and the app's link to the share sheet`() {
        show()
        compose.onNodeWithText("Share ClearList").performScrollTo().performClick()
        val chooser = startedActivity()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val shared = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, shared.action)
        assertEquals("text/plain", shared.type)
        assertEquals("Shop together with ClearList:\nhttps://clearl1st.mwbm.io/get", shared.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `Get ClearList opens the app's link, and Send Feedback writes to iOS's address`() {
        show()
        compose.onNodeWithText("Get ClearList").performScrollTo().performClick()
        val link = startedActivity()
        assertEquals(Intent.ACTION_VIEW, link.action)
        assertEquals(Uri.parse("https://clearl1st.mwbm.io/get"), link.data)
        compose.onNodeWithText("Send Feedback").performScrollTo().performClick()
        val mail = startedActivity()
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals(Uri.parse("mailto:feedback@clearlist.app?subject=Clearlist%20Feedback"), mail.data)
    }

    /**
     * F8 §3 (iOS ViewsSettingsView.swift:898-901): this device's suggestion counts go under the email, where the person can
     * delete them.
     */
    @Test
    fun `Send Feedback puts this device's suggestion counts under the email`() {
        runBlocking {
            SuggestionTallyStore.record(settings, SuggestionTally.Kind.HOTEL_STOP, kept = true)
            SuggestionTallyStore.record(settings, SuggestionTally.Kind.HOTEL_STOP, kept = false)
        }
        show()
        compose.onNodeWithText("Send Feedback").performScrollTo().performClick()
        val mail = startedActivity()
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals(
            Uri.parse(
                "mailto:feedback@clearlist.app?subject=Clearlist%20Feedback" +
                    "&body=%0A%0A%0A---%0ASuggestions%20kept%20as%20offered%3A%20hotel%20stops%201%20of%202.",
            ),
            mail.data,
        )
    }

    @Test
    fun `About shows this build's version`() {
        show()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val expected = "${info.versionName ?: "—"} (${PackageInfoCompat.getLongVersionCode(info)})"
        compose.onNodeWithText(expected).performScrollTo()
    }

    @Test
    fun `Export All Lists hands every list's text to the share sheet as plain text`() {
        runBlocking {
            RoomListStore(db).insertList(
                ClearList(name = "Weekly Shop", emoji = "🛒", listType = ListType.GROCERY),
                listOf(
                    ListItem(name = "Milk", emoji = "🥛", quantity = 2.0, unit = "L"),
                    ListItem(name = "Eggs", emoji = "🥚", isChecked = true),
                ),
            )
        }
        show()
        waitFor { compose.onAllNodesWithText("1 list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Export All Lists (Text)").performScrollTo().performClick()
        waitFor { shadowOf(ApplicationProvider.getApplicationContext<Application>()).peekNextStartedActivity() != null }
        val chooser = startedActivity()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val shared = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, shared.action)
        assertEquals("text/plain", shared.type)
        assertEquals(
            "Clearlist Export\n\n🛒 Weekly Shop\n───────────────\n☐ 🥛 Milk (2 L)\n☑ 🥚 Eggs\n",
            shared.getStringExtra(Intent.EXTRA_TEXT),
        )
    }
}

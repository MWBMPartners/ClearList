package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.lifecycleScope
import com.mwbm.clearlist.core.data.AppIntent
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.SharedListPush
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.designsystem.AppLocales
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.platform.LocalNotificationPrompt
import com.mwbm.clearlist.shell.ClearlistAppShell
import com.mwbm.clearlist.shell.ShellViewModel
import com.mwbm.clearlist.shortcuts.LauncherShortcuts
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The single Activity: the app shell, and the links that open the app (iOS `onOpenURL` and universal links,
 * ClearlistApp.swift:244-258, ContentView.swift:234-239): `clearlist://…` (launcher shortcuts and App Actions among
 * them, `clearlist://shortcut/…`) and the App Link `https://clearl1st.mwbm.io/join`. It is `singleTop`, so a link opened while the app runs reaches this Activity
 * (`onNewIntent`) rather than starting a second one.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val shell: ShellViewModel by viewModels()

    /** A debug build's launch arguments (a style, the gallery's lists); nothing in release. */
    @Inject lateinit var launchArguments: LaunchArguments

    /** Whether the app has asked to post notifications: screens that ask read it (a shared list's, as on iOS). */
    @Inject lateinit var notificationPrompt: NotificationPrompt

    /** The launcher ranks its shortcuts by how often they're used. */
    @Inject lateinit var launcherShortcuts: LauncherShortcuts

    /** English with the person's region, as iOS runs the app (AppLocales, M14b). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLocales.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A link handled before a configuration change isn't handled again.
        if (savedInstanceState == null) {
            applyLaunchArguments(intent)
            openLink(intent)
        }
        setContent {
            // testTags reach UI Automator as resource ids (inventory §6): the app can be driven by iOS's identifiers.
            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                CompositionLocalProvider(LocalNotificationPrompt provides notificationPrompt) {
                    ClearlistAppShell(shell, onDarkModeChanged = ::drawSystemBars)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A booking another app shared waits in the inbox until it is added or discarded (M9b design §1.12): this also covers a
        // share whose launch intent the system didn't deliver to the running app.
        shell.drainBookingInbox()
    }

    override fun onStop() {
        super.onStop()
        // The launcher icon follows the style, changed once the app is off screen (LauncherIcon).
        LauncherIcon.apply(this, shell.theme.value.style)
    }

    /**
     * A link while the app runs. Public so tests can deliver one as the system does. The launch intent is kept
     * (no `setIntent`): links are handled as they arrive, never again after the Activity is recreated.
     */
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyLaunchArguments(intent)
        openLink(intent)
    }

    private fun applyLaunchArguments(intent: Intent?) {
        val extras = intent?.extras ?: return
        lifecycleScope.launch { launchArguments.apply(extras) }
    }

    private fun openLink(intent: Intent?) {
        pushedList(intent)?.let(shell::openLink)
        // A Smart Inbox digest or urgent alert opens the inbox sheet (it names no list).
        pushedInbox(intent)?.let(shell::openInbox)
        // The share target started the app with a shared booking's id: its Import Booking screen opens (M9b design §1.12).
        intent?.getStringExtra(BookingInboxStore.EXTRA_ID)?.let(shell::openSharedBooking)
        if (intent?.action != Intent.ACTION_VIEW) return
        val link = intent.dataString ?: return
        // A browser marks what a web page opens, which may not run a shortcut (AppLinkRouter).
        val fromBrowser = intent.hasCategory(Intent.CATEGORY_BROWSABLE)
        if (!fromBrowser) shortcutIntent(link)?.let(launcherShortcuts::reportUsed)
        shell.openLink(link, fromBrowser)
    }

    /** The intent a launcher shortcut's or App Action's link runs. */
    private fun shortcutIntent(link: String): AppIntent? = (DeepLink.parse(link) as? DeepLink.Shortcut)?.let { AppIntent.of(it.name) }

    /**
     * A shared-list alert FCM showed while the app was in the background opens the app with the message's data as
     * extras: its list opens (iOS `didReceive response` writing `clearlist.openListID`).
     */
    private fun pushedList(intent: Intent?): String? {
        val extras = intent?.extras ?: return null
        // Only the alert's own keys: other apps' extras (a browser's, a launcher's) needn't be text, and Android logs a
        // warning for each one read as text.
        return SharedListPush.openLink(PUSH_TAP_KEYS.associateWith { extras.getString(it) })
    }

    /** A Smart Inbox alert's tap (FCM's data, or the extras [com.mwbm.clearlist.core.platform.ClearlistNotifications.postSmartInbox] sets). */
    private fun pushedInbox(intent: Intent?): InboxNotifyRoute? {
        val extras = intent?.extras ?: return null
        return InboxNotifyRoute.of(listOf(InboxNotifyRoute.KIND_KEY, InboxNotifyRoute.IMPORT_ID_KEY).associateWith { extras.getString(it) })
    }

    private companion object {
        /** What a tap on an alert FCM showed carries that [SharedListPush.openLink] reads. */
        val PUSH_TAP_KEYS =
            listOf(
                SharedListPush.FCM_MESSAGE_ID_KEY,
                SharedListPush.LIST_ID_KEY,
                SharedListPush.BILL_ID_KEY,
                SharedListPush.SETTLEMENT_ID_KEY,
            )
    }

    /** System bar icons follow the app's Light & Dark choice, not only the system's (iOS `preferredColorScheme`). */
    private fun drawSystemBars(dark: Boolean) {
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    }
}

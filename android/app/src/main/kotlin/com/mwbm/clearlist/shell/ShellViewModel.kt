package com.mwbm.clearlist.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppIntent
import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.FirstLeaseGuard
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.InviteRedemption
import com.mwbm.clearlist.core.data.JoinNotice
import com.mwbm.clearlist.core.data.LinkWriteNotice
import com.mwbm.clearlist.core.data.PendingLinkAction
import com.mwbm.clearlist.core.data.RecipeLinkImports
import com.mwbm.clearlist.core.data.RecipeLinkNotice
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.ShortcutReply
import com.mwbm.clearlist.core.data.ShortcutRunner
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.WatchCompanion
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRequests
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.ItemPictureSettings
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.featureslogic.ShellRouting
import com.mwbm.clearlist.core.featureslogic.ShellTab
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountState
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.shortcuts.LauncherShortcuts
import com.mwbm.clearlist.startup.AppSession
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/** The design system's style for a saved style: the same choice, matched by its iOS raw value. */
fun AppStyle.clearlistStyle(): ClearlistStyle = ClearlistStyle.fromRaw(raw)

/** Settings ▸ Appearance: the style, and Light & Dark (iOS `appStyled()` and `preferredColorScheme`, ClearlistApp.swift:126-135). */
data class ThemeChoice(
    val style: ClearlistStyle,
    val colorScheme: AppColorScheme,
) {
    /** Dark when chosen, or when following a system that is dark. */
    fun isDark(systemIsDark: Boolean): Boolean =
        when (colorScheme) {
            AppColorScheme.SYSTEM -> systemIsDark
            AppColorScheme.LIGHT -> false
            AppColorScheme.DARK -> true
        }

    companion object {
        fun of(settings: AppSettings): ThemeChoice =
            ThemeChoice(settings[AppSetting.APP_STYLE].clearlistStyle(), settings[AppSetting.COLOR_SCHEME])
    }
}

/** What the app opens on (ClearlistApp.swift:185-210). */
sealed interface Gate {
    /** Nobody signed in, and local-only use not chosen: the sign-in screen (iOS `AuthView(isAppGate: true)`). */
    data object SignIn : Gate

    /** The tabs, for one account generation: a new [lease] rebuilds them (iOS `.id(accountGeneration)`). */
    data class Main(
        val lease: AccountLease,
    ) : Gate

    companion object {
        fun of(
            account: AccountState,
            skippedAuth: Boolean,
        ): Gate = if (account.isAuthenticated || skippedAuth) Main(account.lease) else SignIn
    }
}

/**
 * The app shell's state (iOS `ClearlistApp` and `ContentView`): the theme from Settings, the gate, links that open
 * the app, the join alert, and the start-up pipeline once the tabs appear.
 */
@HiltViewModel
class ShellViewModel
    @Inject
    constructor(
        private val settings: AppSettings,
        private val auth: AuthClient,
        private val router: AppLinkRouter,
        private val invites: InviteRedemption,
        private val recipeLinks: RecipeLinkImports,
        private val session: AppSession,
        private val shortcuts: ShortcutRunner,
        /** "What should others call you?" before a join, when the profile has no name (ContentView.swift:88). */
        val joinNamePrompter: DisplayNamePrompter,
        private val watch: WatchCompanion,
        /** A booking another app shared waits here for review (M9b design §1.12). */
        private val bookingInbox: BookingInboxStore,
        /** Ranks a shortcut after the person confirms it. */
        private val launcherShortcuts: LauncherShortcuts,
        /** Whether ClearList V2's tabs are on. */
        private val v2Switch: V2Switch,
        private val homeFeed: HomeFeedStore,
        private val cookingLauncher: CookingLauncher,
        rememberedEmoji: RememberedEmoji,
    ) : ViewModel() {
        private val leases = FirstLeaseGuard(ClearList.GUEST_SCOPE) { router.accountChanged() }

        init {
            viewModelScope.launch {
                auth.account.collect { leases.shown(it.lease.scope) }
            }
        }

        val theme: StateFlow<ThemeChoice> =
            combine(settings.flow(AppSetting.APP_STYLE), settings.flow(AppSetting.COLOR_SCHEME)) { style, scheme ->
                ThemeChoice(style.clearlistStyle(), scheme)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeChoice.of(settings))

        /** What item pictures are drawn by. */
        val pictures: StateFlow<ItemPictureSettings> =
            combine(settings.flow(AppSetting.ITEM_PICTURES), rememberedEmoji.observe(), ::ItemPictureSettings)
                .stateIn(viewModelScope, SharingStarted.Eagerly, ItemPictureSettings(settings[AppSetting.ITEM_PICTURES]))

        val gate: StateFlow<Gate> =
            combine(auth.account, settings.flow(AppSetting.SKIPPED_AUTH), Gate::of)
                .stateIn(viewModelScope, SharingStarted.Eagerly, Gate.of(auth.account.value, settings[AppSetting.SKIPPED_AUTH]))

        val v2: StateFlow<Boolean> = v2Switch.on.stateIn(viewModelScope, SharingStarted.Eagerly, v2Switch.isOn)

        /** What cooking is open with, over everything; null when closed. */
        val cooking: StateFlow<CookingRequest?> get() = cookingLauncher.request

        fun openCooking() {
            if (v2Switch.isOn) cookingLauncher.open()
        }

        fun closeCooking() = cookingLauncher.close()

        /**
         * The tab the shell starts on (iOS `ShellRouting.initial`): the chosen start screen, unless a widget, link or
         * notification is waiting to open something, which the Lists tab does.
         */
        fun launchTab(): ShellTab {
            // "Show today" wins over the chosen start screen.
            if (settings[AppSetting.OPEN_TODAY]) return ShellTab.HOME
            val waiting =
                settings[AppSetting.OPEN_LIST_ID].isNotEmpty() ||
                    settings[AppSetting.OPEN_RECEIPT_SCANNER] ||
                    settings[AppSetting.OPEN_INBOX] ||
                    settings[AppSetting.OPEN_GROUP_ID].isNotEmpty() ||
                    openInbox.value != null
            return ShellRouting.initial(settings[AppSetting.V2_START_SCREEN], waiting)
        }

        /** A list or folder was opened: Home offers the ones used most. */
        fun opened(id: UUID) {
            viewModelScope.launch { homeFeed.recordOpen(id) }
        }

        /** A list Home is asked to open (`clearlist.openListID`): the Lists tab comes forward for it (ContentView.swift:230-233). */
        val openListId: StateFlow<String> =
            settings.flow(AppSetting.OPEN_LIST_ID).stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.OPEN_LIST_ID])

        /** `clearlist://scan` or a tile asked for the receipt scanner (docs/widgets/DESIGN.md W21; iOS `openReceiptScanner`). */
        val openReceiptScanner: StateFlow<Boolean> =
            settings
                .flow(AppSetting.OPEN_RECEIPT_SCANNER)
                .stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.OPEN_RECEIPT_SCANNER])

        /** `clearlist://inbox` asked for the Smart Inbox sheet. */
        val openInboxLink: StateFlow<Boolean> =
            settings.flow(AppSetting.OPEN_INBOX).stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.OPEN_INBOX])

        /** `clearlist://today` asked for V2's Home. */
        val openToday: StateFlow<Boolean> =
            settings.flow(AppSetting.OPEN_TODAY).stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.OPEN_TODAY])

        /** A group's page `clearlist://group` asked for (its lowercase id). */
        val openGroupId: StateFlow<String> =
            settings.flow(AppSetting.OPEN_GROUP_ID).stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.OPEN_GROUP_ID])

        /** `clearlist://ask`: the words for Ask's field, never sent by being there. */
        val askLink: StateFlow<String?> get() = router.askRequest

        fun askLinkHandled() = router.askHandled()

        /** Forgets a widget link's request once the shell has acted on it (each opens once). */
        fun widgetLinkHandled(setting: AppSetting<*>) {
            viewModelScope.launch {
                try {
                    settings.remove(setting)
                } catch (_: java.io.IOException) {
                    // Not saved: the next launch drops it with the other open requests.
                }
            }
        }

        private val inboxRequests = InboxNotifyRequests()

        /** A tapped Smart Inbox digest or urgent alert asks for the inbox sheet (iOS `InboxNotifyRoute`, `openInbox`). */
        val openInbox: StateFlow<InboxNotifyRoute?> get() = inboxRequests.pending

        fun openInbox(route: InboxNotifyRoute) = inboxRequests.store(route)

        /** The sheet was opened for the request: one tap opens it once. */
        fun inboxOpened() {
            inboxRequests.consume()
        }

        private val sharedBookingId = MutableStateFlow<String?>(null)

        /** The shared booking whose Import Booking screen is up (its id in [BookingInboxStore]), if any. */
        val sharedBooking: StateFlow<String?> = sharedBookingId.asStateFlow()

        /** Entries the person chose "Keep for Later" for: not shown again until the app next starts or is opened by a share. */
        private val keptBookings = HashSet<String>()

        /**
         * A share opened the app with [id] (iOS can't: its extension only queues, ContentView presents the oldest on
         * foreground; M9b design §1.12, D11): that entry's screen comes up at once, unless another is being reviewed. An id that
         * isn't this account's, or is gone, shows nothing.
         */
        fun openSharedBooking(id: String) {
            if (sharedBookingId.value != null) return
            keptBookings.remove(id)
            if (bookingInbox.entry(id, auth.accountScope) != null) sharedBookingId.value = id
        }

        /** The app started (or the tabs appeared): old shared files are swept, and the oldest waiting booking is shown. */
        fun drainBookingInbox() {
            viewModelScope.launch {
                bookingInbox.sweep()
                if (sharedBookingId.value != null) return@launch
                sharedBookingId.value = bookingInbox.entries(auth.accountScope).firstOrNull { it.id !in keptBookings }?.id
            }
        }

        /** The booking's screen closed: it was added or discarded (the next waiting one is shown), or put off. */
        fun bookingClosed(keepForLater: Boolean = false) {
            sharedBookingId.value?.let { if (keepForLater) keptBookings += it }
            sharedBookingId.value = null
            drainBookingInbox()
        }

        val joinNotice: StateFlow<JoinNotice?> get() = invites.notice

        /** "Couldn't Import Recipe" for a recipe link that failed (ContentView.swift:634, :648). */
        val recipeNotice: StateFlow<RecipeLinkNotice?> get() = recipeLinks.notice

        /** A launcher shortcut's or App Action's reply (iOS: what Siri shows and says for an App Intent). */
        val shortcutReply: StateFlow<ShortcutReply?> get() = shortcuts.reply

        /** Export Analytics Data's JSON, for the share sheet. */
        val shortcutExport: StateFlow<String?> get() = shortcuts.export

        /** Why the phone refused a watch's tick: "Couldn't Save Changes" (ContentView.swift:222-224, :248-254). */
        val watchRefusal: StateFlow<String?> get() = watch.refusal

        fun watchRefusalSeen() = watch.refusalSeen()

        /** The write a link is waiting to confirm. */
        val pendingLink: StateFlow<PendingLinkAction?> get() = router.pending

        /** An add-items link named a list that is not on this device. */
        val linkNotice: StateFlow<LinkWriteNotice?> get() = router.linkNotice

        /**
         * A link, and a booking extra, that opened the app. Writes wait in [pendingLink]. A list opens at once. A
         * booking id is opened only when the parser accepts it.
         */
        fun receive(
            link: String?,
            bookingRaw: String?,
            bookingPresent: Boolean,
            fromBrowser: Boolean,
        ) {
            saving {
                router
                    .receive(link, bookingRaw, bookingPresent, fromBrowser, gate.value == Gate.SignIn)
                    ?.let(::openSharedBooking)
            }
        }

        /** A link with no booking extra (a notification tap, a widget, a test). */
        fun openLink(
            link: String,
            fromBrowser: Boolean = false,
        ) {
            receive(link, null, false, fromBrowser)
        }

        /** Confirm [expected], the action the sheet was showing. A shortcut is ranked only after it applies. */
        fun confirmPendingLink(expected: PendingLinkAction) {
            val shortcut = (expected as? PendingLinkAction.Shortcut)?.link
            saving {
                if (router.confirm(expected)) {
                    shortcut?.let { AppIntent.of(it.name) }?.let(launcherShortcuts::reportUsed)
                }
            }
        }

        /** Cancel the waiting link. No list data is written. */
        fun cancelPendingLink() {
            saving { router.cancel() }
        }

        /** The app left the foreground: the sheet is dropped. A stored invite token is kept. */
        fun abandonPendingLink() {
            saving { router.abandon() }
        }

        /** Back in the foreground: a stored invite is offered again, on a fresh sheet. */
        fun restorePendingInvite() {
            saving { router.presentStoredInvite() }
        }

        fun dismissLinkNotice() = router.dismissLinkNotice()

        /** "Continue without signing in" (ViewsAuthView.swift:153-155). */
        fun continueWithoutSigningIn() {
            saving { settings.set(AppSetting.SKIPPED_AUTH, true) }
        }

        fun dismissJoinNotice() = invites.dismissNotice()

        fun dismissRecipeNotice() = recipeLinks.dismissNotice()

        fun shortcutReplyShown() = shortcuts.replyShown()

        fun shortcutExportShared() = shortcuts.exportShared()

        /**
         * The tabs appeared for [lease]. The first time does not drop a sheet the launching link just opened.
         * A later account change is handled by [leases]. The start-up pipeline may present a stored invite.
         */
        fun accountShown(lease: AccountLease) {
            viewModelScope.launch {
                session.mainShown(lease)
            }
        }

        /** A setting that can't be written keeps its old value; the screen stays as it is (iOS can't fail here). */
        private fun saving(write: suspend () -> Unit) {
            viewModelScope.launch {
                try {
                    write()
                } catch (_: IOException) {
                    // Nothing changed, so there is nothing to undo.
                }
            }
        }
    }

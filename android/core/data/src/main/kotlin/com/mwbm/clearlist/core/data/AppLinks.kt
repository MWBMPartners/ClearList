package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.OutgoingShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/** Why a join didn't happen, for the app to show as "Couldn't Join List" (ContentView.swift:240-247). */
public sealed interface JoinNotice {
    /** Signed out: the invite waits for sign-in (ContentView.swift:554-559). */
    public data object SignInToJoin : JoinNotice

    /**
     * The join failed (ContentView.swift:577-579): [message] is iOS's `error.localizedDescription`, the server's or
     * the engine's wording, or for a request that got no reply `NSURLError`'s ([SharedListError.describe]).
     */
    public data class Failed(
        val message: String,
    ) : JoinNotice
}

/**
 * Asks for a display name, when one is needed, before a join (iOS `displayNamePrompt(before:)`,
 * ViewsComponentsDisplayNamePrompt.swift:51-95): the app's [DisplayNamePrompter], whose sheet the shell shows.
 */
public fun interface DisplayNameGate {
    public suspend fun beforeJoining(join: suspend () -> Unit)

    public companion object {
        /** No prompt: the join runs at once, as iOS runs it when no prompt is needed. */
        public val NONE: DisplayNameGate = DisplayNameGate { join -> join() }
    }
}

/**
 * The invite kept until it is joined, cancelled or 24 hours old: its token and when it was kept. Two settings, changed and
 * read as one: the app looks for a waiting invite as it opens, while the link that opened it is still being kept, and a
 * token seen without its time would be dropped as expired.
 */
internal class StoredInvite(
    private val settings: AppSettings,
    private val clock: () -> Long,
) {
    private val changing = Mutex()

    val waiting: Flow<Boolean> =
        combine(settings.flow(AppSetting.PENDING_INVITE_TOKEN), settings.flow(AppSetting.PENDING_INVITE_SAVED_AT)) { token, saved ->
            token.isNotEmpty() && inWindow(saved)
        }

    suspend fun keep(token: String): Unit = changing.withLock { set(token, clock() / 1000L) }

    suspend fun forget(): Unit = changing.withLock { set("", 0L) }

    /** The token while it is inside its 24 hour window, or null after an expired one is dropped. Never restarts the window. */
    suspend fun live(): String? =
        changing.withLock {
            val token = settings[AppSetting.PENDING_INVITE_TOKEN]
            if (token.isNotEmpty() && !inWindow(settings[AppSetting.PENDING_INVITE_SAVED_AT])) {
                set("", 0L)
                return null
            }
            token.ifEmpty { null }
        }

    private suspend fun set(
        token: String,
        savedAt: Long,
    ) {
        settings.set(AppSetting.PENDING_INVITE_TOKEN, token)
        settings.set(AppSetting.PENDING_INVITE_SAVED_AT, savedAt)
    }

    /** A missing time, a clock that moved backwards, or more than 24 hours is outside it. */
    private fun inWindow(saved: Long): Boolean {
        val now = clock() / 1000L
        return saved != 0L && now >= saved && now - saved <= LinkConfirmationCopy.INVITE_TTL_SECONDS
    }
}

/**
 * Joining a shared list from an invite (iOS ContentView `handleJoinToken`, `redeemInvite`, `join(token:)`).
 * Signed out, the token waits in [AppSetting.PENDING_INVITE_TOKEN]. After sign-in it is shown for confirmation;
 * nothing is joined until Confirm. [DisplayNamePrompt] runs after that confirmation, and is not itself the
 * confirmation. Use from the main thread.
 */
public class InviteRedemption(
    private val auth: AuthClient,
    private val settings: AppSettings,
    private val engine: SharedListSyncEngine,
    private val scope: CoroutineScope,
    private val nameGate: DisplayNameGate = DisplayNameGate.NONE,
    clock: () -> Long = { System.currentTimeMillis() },
) {
    internal val stored = StoredInvite(settings, clock)

    private val mutableNotice = MutableStateFlow<JoinNotice?>(null)

    /** The alert to show, until [dismissNotice]. */
    public val notice: StateFlow<JoinNotice?> get() = mutableNotice.asStateFlow()

    /** Signed in to an account. A skipped sign-in is not this. */
    public val signedIn: Boolean get() = auth.isAuthenticated

    public fun dismissNotice() {
        mutableNotice.value = null
    }

    /** A waiting invite tapped while signed out. The stored token and its window are left as they are. */
    public fun askToSignIn() {
        mutableNotice.value = JoinNotice.SignInToJoin
    }

    /** An invite opened in the app (ContentView.swift:549-562). */
    public suspend fun handleJoinToken(token: String) {
        // A link can arrive before the launch pipeline has run: configure is idempotent.
        engine.configure()
        if (!auth.isAuthenticated) {
            stored.keep(token)
            mutableNotice.value = JoinNotice.SignInToJoin
            return
        }
        redeem(token)
    }

    /** The name prompt (when needed), then the join; the list opens on success (ContentView.swift:564-581). */
    private fun redeem(token: String) {
        val lease = auth.accountLease
        scope.launch {
            nameGate.beforeJoining {
                try {
                    auth.validate(lease)
                    val listId = engine.joinList(token)
                    auth.validate(lease)
                    // Home opens it (iOS writes the id for HomeView to observe).
                    settings.set(AppSetting.OPEN_LIST_ID, listId.toString())
                } catch (_: CancellationException) {
                    // The account changed (the invite belonged to the old one): nothing to show. A real cancellation ends here.
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    mutableNotice.value = JoinNotice.Failed(SharedListError.describe(e))
                }
            }
        }
    }
}

/**
 * What adding items from a link and importing a shared recipe do (ContentView.swift): [ListLinkImports] adds a
 * link's items to its list, and hands a recipe link to [RecipeLinkImports]. [NOT_YET] does nothing, as iOS does when
 * a link's list isn't there.
 */
public interface LinkedItemImports {
    public suspend fun addItems(link: DeepLink.AddItems)

    public suspend fun importRecipe(link: DeepLink.Recipe)

    public companion object {
        public val NOT_YET: LinkedItemImports =
            object : LinkedItemImports {
                override suspend fun addItems(link: DeepLink.AddItems) = Unit

                override suspend fun importRecipe(link: DeepLink.Recipe) = Unit
            }
    }
}

/** Why an add-items link did not write. */
public enum class LinkWriteNotice {
    /** No visible copy on this device. A hidden list is the same. */
    LIST_MISSING,

    /** The account can only view the list. */
    VIEW_ONLY,

    /** The list could not be read. The items are not added and are not reported as written. */
    LOOKUP_FAILED,
}

/**
 * Routes a link that opened the app. While the sign-in screen is showing only an invite is kept, for confirmation
 * after sign-in (ClearlistApp.swift). In the app, opening a list is immediate. A join, added items, a recipe or a
 * shortcut that writes is held in [pending] until [confirm]. [confirm] applies that write only when [expected] is
 * still the action on the sheet; anything else does nothing. [cancel] writes no list data. A join token is stored
 * when the link arrives, which is not a list write. A new join replaces that token. Any other link drops the sheet
 * and leaves the token. [cancel] of a join forgets the token. [abandon] drops the sheet and keeps the token, so
 * [presentStoredInvite] can offer a fresh Join sheet later. That offer never joins by itself. The token is dropped
 * 24 hours after it was stored ([LinkConfirmationCopy.INVITE_TTL_SECONDS]); the invite's own expiry is not known
 * here. [accountChanged] drops the sheet and the token. A shortcut that does not write runs at once. Export
 * Analytics Data does write, in the sense that it hands data out, so it waits for the sheet. An invite this device
 * is sending ([OutgoingShare]) is never taken as a join. A shortcut a web page opened is ignored. The AI &
 * Automation switches are not consulted here. The token is never logged. Widget links navigate, and a web page
 * cannot open them.
 */
public class AppLinkRouter(
    private val settings: AppSettings,
    private val outgoingShare: OutgoingShare,
    private val invites: InviteRedemption,
    private val imports: LinkedItemImports = LinkedItemImports.NOT_YET,
    private val listNames: LinkListNames = LinkListNames.UNKNOWN,
    private val shortcuts: ShortcutLinks = ShortcutLinks.NONE,
    private val widgetLinks: WidgetLinks = WidgetLinks.NONE,
) {
    private val mutablePending = MutableStateFlow<PendingLinkAction?>(null)
    private val mutableNotice = MutableStateFlow<LinkWriteNotice?>(null)

    private val mutableAsk = MutableStateFlow<String?>(null)

    /** A shortcut asked for Ask ClearList, with these words for the field ("" for none), until [askHandled]. */
    public val askRequest: StateFlow<String?> = mutableAsk.asStateFlow()

    public fun askHandled() {
        mutableAsk.value = null
    }

    /** The write waiting on the sheet, if any. */
    public val pending: StateFlow<PendingLinkAction?> = mutablePending.asStateFlow()

    /** A list an add-items link named that is not on this device, until [dismissLinkNotice]. */
    public val linkNotice: StateFlow<LinkWriteNotice?> = mutableNotice.asStateFlow()

    public fun dismissLinkNotice() {
        mutableNotice.value = null
    }

    /** Whether an invite link this phone opened is still waiting, for the Groups tab. */
    public val waitingInvite: Flow<Boolean> = invites.stored.waiting

    /** The waiting invite, tapped: the Join question again, or "sign in first". Never joins by itself. */
    public suspend fun openStoredInvite() {
        if (invites.signedIn) {
            presentStoredInvite()
        } else if (invites.stored.live() != null) {
            invites.askToSignIn()
        }
    }

    /** The waiting invite, dismissed: as Cancel on its question. */
    public suspend fun forgetStoredInvite() {
        if (mutablePending.value is PendingLinkAction.Join) mutablePending.value = null
        invites.stored.forget()
    }

    /** On the sign-in screen (signed out, not skipped). The token is kept and not joined. */
    public suspend fun openOnSignIn(link: String) {
        val token = outgoingShare.incomingToken(link) ?: return
        invites.stored.keep(token)
    }

    /**
     * In the app. [fromBrowser] when a web page opened it (Android's `CATEGORY_BROWSABLE`). Returns a validated
     * booking id when [receive] is given one; [open] never has one.
     */
    public suspend fun open(
        link: String,
        fromBrowser: Boolean = false,
    ): String? = receive(link, null, false, fromBrowser, onSignIn = false)

    /**
     * The link and [BookingInboxStore.EXTRA_ID] together. [onSignIn] keeps a join token and does not show a write.
     * A booking id is returned only when [LinkIntake.booking] accepts it. Navigation (a list, a booking) is applied
     * by the caller for the booking id, and here for a list. Writes are only stored in [pending].
     */
    public suspend fun receive(
        link: String?,
        bookingRaw: String?,
        bookingExtraPresent: Boolean,
        fromBrowser: Boolean,
        onSignIn: Boolean,
    ): String? {
        // A new intent dismisses the sheet. The stored invite token stays unless this link is itself a join,
        // in which case the new token replaces it.
        mutablePending.value = null
        val bookingId = (LinkIntake.booking(bookingRaw, bookingExtraPresent) as? BookingIntake.Open)?.id
        if (onSignIn) {
            if (!link.isNullOrEmpty()) openOnSignIn(link)
            return bookingId
        }
        if (!link.isNullOrEmpty()) {
            when (val decision = LinkIntake.decide(link, fromBrowser, outgoingShare::isSuppressed)) {
                null -> Unit
                is LinkDecision.OpenList -> applyOpenList(decision.link)
                is LinkDecision.Widget -> if (!fromBrowser) openWidgetLink(decision.route)
                is LinkDecision.Pending -> {
                    if (decision.action is PendingLinkAction.Join) {
                        invites.stored.forget()
                    }
                    hold(decision.action)
                }
                is LinkDecision.RunShortcut -> shortcuts.run(decision.link)
            }
        }
        return bookingId
    }

    /**
     * After sign-in, or when the app returns to the foreground, a stored invite is offered on a fresh Join sheet.
     * Confirm is still required. This never calls [InviteRedemption.handleJoinToken]. An expired token is dropped
     * and nothing is shown.
     */
    public suspend fun presentStoredInvite() {
        // Drop an expired token even when signed out. The sheet is only for a signed-in account, and only when
        // nothing else is already waiting.
        val token = invites.stored.live() ?: return
        if (!invites.signedIn || mutablePending.value != null) return
        show(PendingLinkAction.Join(token, LinkConfirmationCopy.JOIN))
    }

    /**
     * Performs [expected] when it is still the action on the sheet. A different action, or none, does nothing: the
     * sheet stays, and nothing is written. Returns whether [expected] was applied.
     */
    public suspend fun confirm(expected: PendingLinkAction): Boolean {
        val shown = mutablePending.value
        if (shown == null || shown != expected) return false
        mutablePending.value = null
        when (val action = shown) {
            is PendingLinkAction.Join -> {
                invites.stored.forget()
                invites.handleJoinToken(action.token)
            }
            is PendingLinkAction.AddItems -> confirmAddItems(action)
            is PendingLinkAction.Recipe -> imports.importRecipe(action.link)
            is PendingLinkAction.Shortcut -> shortcuts.run(action.link)
        }
        return true
    }

    /**
     * Drops [pending]. No list data is written. A join token was stored when the link arrived; cancelling that join
     * forgets the token so it is not joined later.
     */
    public suspend fun cancel() {
        if (mutablePending.value is PendingLinkAction.Join) {
            invites.stored.forget()
        }
        mutablePending.value = null
    }

    /**
     * The app left the foreground. The sheet is dropped. The stored invite token stays, and [presentStoredInvite]
     * offers a fresh sheet when the app returns. A configuration change does not call this.
     */
    public suspend fun abandon() {
        mutablePending.value = null
    }

    /** Sign-out or a change from one account to another. The sheet and the stored invite token are both dropped. */
    public suspend fun accountChanged() {
        mutablePending.value = null
        invites.stored.forget()
    }

    private suspend fun hold(action: PendingLinkAction) {
        when (action) {
            is PendingLinkAction.Join -> {
                if (!invites.signedIn) {
                    invites.handleJoinToken(action.token)
                    return
                }
                invites.stored.keep(action.token)
                show(action)
            }
            is PendingLinkAction.AddItems -> holdAddItems(action)
            else -> show(action)
        }
    }

    private fun show(action: PendingLinkAction) {
        mutablePending.value = action
    }

    private suspend fun holdAddItems(action: PendingLinkAction.AddItems) {
        when (val access = listNames.access(action.link.listId)) {
            is ListAccess.Writable ->
                show(
                    action.copy(
                        summary = LinkConfirmationCopy.addItems(action.link.items.size, access.name, action.link.recipe),
                    ),
                )
            ListAccess.Missing -> mutableNotice.value = LinkWriteNotice.LIST_MISSING
            ListAccess.ViewOnly -> mutableNotice.value = LinkWriteNotice.VIEW_ONLY
            ListAccess.Unavailable -> mutableNotice.value = LinkWriteNotice.LOOKUP_FAILED
        }
    }

    private suspend fun confirmAddItems(action: PendingLinkAction.AddItems) {
        when (listNames.access(action.link.listId)) {
            is ListAccess.Writable -> {
                imports.addItems(action.link)
                settings.set(AppSetting.OPEN_LIST_ID, action.link.listId)
            }
            ListAccess.Missing -> mutableNotice.value = LinkWriteNotice.LIST_MISSING
            ListAccess.ViewOnly -> mutableNotice.value = LinkWriteNotice.VIEW_ONLY
            ListAccess.Unavailable -> mutableNotice.value = LinkWriteNotice.LOOKUP_FAILED
        }
    }

    /** Home opens it, on the Lists tab. A bill, a trip day and a payment are stored first. */
    private suspend fun applyOpenList(route: DeepLink.OpenList) {
        route.billId?.let { settings.set(AppSetting.OPEN_BILL_ID, it) }
        route.tripDay?.let { settings.set(AppSetting.OPEN_TRIP_DAY, it) }
        route.settlementId?.let { settings.set(AppSetting.OPEN_SETTLEMENT_ID, it) }
        settings.set(AppSetting.OPEN_LIST_ID, route.listId)
    }

    /**
     * Acts on a widget link. An unknown or invisible id opens nothing, so the person stays on Home (Home drops the request
     * after 30 seconds, whether or not the list ever arrives).
     */
    private suspend fun openWidgetLink(route: DeepLink.Widget) {
        when (route) {
            is DeepLink.Widget.Add -> openList(route.listId, ListOpenAction.ADD)
            is DeepLink.Widget.Shop -> openList(route.listId, ListOpenAction.SHOP)
            is DeepLink.Widget.Review -> openList(route.listId, ListOpenAction.REVIEW)
            is DeepLink.Widget.Ask -> mutableAsk.value = route.question
            DeepLink.Widget.Scan -> settings.set(AppSetting.OPEN_RECEIPT_SCANNER, true)
            // The shell opens the sheet only when the inbox is on; with it off the link lands on Home.
            DeepLink.Widget.Inbox -> settings.set(AppSetting.OPEN_INBOX, true)
            DeepLink.Widget.Today -> settings.set(AppSetting.OPEN_TODAY, true)
            is DeepLink.Widget.Group -> {
                val id = Ids.parse(route.groupId) ?: return
                if (widgetLinks.isVisibleGroup(id)) settings.set(AppSetting.OPEN_GROUP_ID, route.groupId)
            }
            is DeepLink.Widget.Directions -> {
                val trip = Ids.parse(route.tripId) ?: return
                val plan = Ids.parse(route.planId) ?: return
                when (val target = widgetLinks.directions(trip, plan)) {
                    is DirectionsTarget.Maps -> widgetLinks.openDirections(target.place)
                    is DirectionsTarget.Day -> {
                        dayLinkFor(target)?.let { settings.set(AppSetting.OPEN_TRIP_DAY, it) }
                        settings.set(AppSetting.OPEN_LIST_ID, target.tripId)
                    }
                    DirectionsTarget.None -> Unit
                }
            }
        }
    }

    /** Opens [listId] and asks its screen to do [action] once it is up (the action first, so a screen that sees the list sees it). */
    private suspend fun openList(
        listId: String,
        action: ListOpenAction,
    ) {
        settings.set(AppSetting.OPEN_LIST_ACTION, action.stored(listId))
        settings.set(AppSetting.OPEN_LIST_ID, listId)
    }
}

/**
 * The first time an account is shown, a launching link is left alone. A later change away from [guestScope]
 * drops the sheet and the stored invite. Signing in from the guest keeps the token.
 */
public class FirstLeaseGuard(
    private val guestScope: String,
    private val onLaterChange: suspend () -> Unit,
) {
    private var seen: String? = null

    public suspend fun shown(scope: String) {
        val previous = seen
        seen = scope
        if (previous != null && previous != scope && previous != guestScope) onLaterChange()
    }
}

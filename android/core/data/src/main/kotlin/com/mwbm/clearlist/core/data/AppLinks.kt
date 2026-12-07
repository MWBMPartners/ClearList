package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.OutgoingShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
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
) {
    private val mutableNotice = MutableStateFlow<JoinNotice?>(null)

    /** The alert to show, until [dismissNotice]. */
    public val notice: StateFlow<JoinNotice?> get() = mutableNotice.asStateFlow()

    /** Signed in to an account. A skipped sign-in is not this. */
    public val signedIn: Boolean get() = auth.isAuthenticated

    public fun dismissNotice() {
        mutableNotice.value = null
    }

    /** An invite opened in the app (ContentView.swift:549-562). */
    public suspend fun handleJoinToken(token: String) {
        // A link can arrive before the launch pipeline has run: configure is idempotent.
        engine.configure()
        if (!auth.isAuthenticated) {
            settings.set(AppSetting.PENDING_INVITE_TOKEN, token)
            mutableNotice.value = JoinNotice.SignInToJoin
            return
        }
        redeem(token)
    }

    /**
     * Does not join. An invite kept before sign-in is presented by [AppLinkRouter.presentStoredInvite], and only
     * Confirm calls [handleJoinToken].
     */
    public suspend fun redeemPendingIfPossible(): Unit = Unit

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

/**
 * Routes a link that opened the app. While the sign-in screen is showing only an invite is kept, for confirmation
 * after sign-in (ClearlistApp.swift). In the app, opening a list is immediate. A join, added items, a recipe or a
 * shortcut is held in [pending] until [confirm]; [cancel] writes nothing. An invite this device is sending
 * ([OutgoingShare]) is never taken as a join. A shortcut a web page opened is ignored. The AI & Automation switches
 * are not consulted here. Widget links navigate, and a web page cannot open them.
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

    /** The write waiting for Confirm, if any. */
    public val pending: StateFlow<PendingLinkAction?> = mutablePending.asStateFlow()

    /** On the sign-in screen (signed out, not skipped). The token is kept and not joined. */
    public suspend fun openOnSignIn(link: String) {
        val token = outgoingShare.incomingToken(link) ?: return
        settings.set(AppSetting.PENDING_INVITE_TOKEN, token)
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
                is LinkDecision.Pending -> hold(decision.action)
            }
        }
        return bookingId
    }

    /** After sign-in, a stored invite becomes a confirmation. It is not joined. */
    public suspend fun presentStoredInvite() {
        if (!invites.signedIn || mutablePending.value != null) return
        val token = settings[AppSetting.PENDING_INVITE_TOKEN].takeIf { it.isNotEmpty() } ?: return
        mutablePending.value = PendingLinkAction.Join(token, LinkConfirmationCopy.join())
    }

    /** Performs [pending]. Does nothing when nothing is waiting. */
    public suspend fun confirm() {
        val action = mutablePending.value ?: return
        mutablePending.value = null
        when (action) {
            is PendingLinkAction.Join -> {
                settings.set(AppSetting.PENDING_INVITE_TOKEN, "")
                invites.handleJoinToken(action.token)
            }
            is PendingLinkAction.AddItems -> imports.addItems(action.link)
            is PendingLinkAction.Recipe -> imports.importRecipe(action.link)
            is PendingLinkAction.Shortcut -> shortcuts.run(action.link)
        }
    }

    /** Drops [pending]. A waiting join token is forgotten. Nothing is written. */
    public suspend fun cancel() {
        if (mutablePending.value is PendingLinkAction.Join) {
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "")
        }
        mutablePending.value = null
    }

    private suspend fun hold(action: PendingLinkAction) {
        when (action) {
            is PendingLinkAction.Join -> {
                if (!invites.signedIn) {
                    invites.handleJoinToken(action.token)
                    return
                }
                settings.set(AppSetting.PENDING_INVITE_TOKEN, action.token)
                mutablePending.value = action
            }
            is PendingLinkAction.AddItems -> {
                forgetReplacedJoin()
                mutablePending.value = action.copy(summary = described(action))
            }
            else -> {
                forgetReplacedJoin()
                mutablePending.value = action
            }
        }
    }

    private suspend fun described(action: PendingLinkAction.AddItems): String {
        val name =
            try {
                listNames.name(action.link.listId)
            } catch (_: IOException) {
                null
            }
        return LinkConfirmationCopy.addItems(action.link.items.size, name, action.link.recipe)
    }

    private suspend fun forgetReplacedJoin() {
        if (mutablePending.value is PendingLinkAction.Join) {
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "")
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
            DeepLink.Widget.Scan -> settings.set(AppSetting.OPEN_RECEIPT_SCANNER, true)
            // The shell opens the sheet only when the inbox is on; with it off the link lands on Home.
            DeepLink.Widget.Inbox -> settings.set(AppSetting.OPEN_INBOX, true)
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

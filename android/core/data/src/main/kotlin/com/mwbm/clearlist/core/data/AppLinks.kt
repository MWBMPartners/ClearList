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
import kotlin.coroutines.cancellation.CancellationException

/** Why a join didn't happen, for the app to show as "Couldn't Join List" (ContentView.swift:240-247). */
public sealed interface JoinNotice {
    /** Signed out: the invite waits for sign-in (ContentView.swift:555-560). */
    public data object SignInToJoin : JoinNotice

    /**
     * The join failed (ContentView.swift:578-580): [message] is iOS's `error.localizedDescription`, the server's or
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
 * Joining a shared list from an invite (iOS ContentView `handleJoinToken`, `redeemInvite`, `join(token:)` and
 * `redeemPendingInviteIfPossible`, ContentView.swift:548-591). Signed out, the token waits in
 * [AppSetting.PENDING_INVITE_TOKEN] until the user signs in. Use from the main thread.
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

    public fun dismissNotice() {
        mutableNotice.value = null
    }

    /** An invite opened in the app (ContentView.swift:550-563). */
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

    /** At launch, an invite captured before sign-in (ContentView.swift:584-591). */
    public suspend fun redeemPendingIfPossible() {
        if (!auth.isAuthenticated) return
        val token = settings[AppSetting.PENDING_INVITE_TOKEN].takeIf { it.isNotEmpty() } ?: return
        settings.set(AppSetting.PENDING_INVITE_TOKEN, "")
        engine.configure()
        redeem(token)
    }

    /** The name prompt (when needed), then the join; the list opens on success (ContentView.swift:565-582). */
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
 * Routes a link that opened the app. While the sign-in screen is showing only an invite is kept, for after sign-in
 * (ClearlistApp.swift:244-258); in the app every route is handled (ContentView.swift:529-546). An invite this device
 * is sending ([OutgoingShare]) is never taken as a join. A shortcut ([DeepLink.Shortcut], a launcher shortcut or an
 * App Action) runs one of iOS's App Intents through [shortcuts], unless a web page opened it: iOS's intents can't be
 * run from a page, so one that asks to read or change the lists that way does nothing.
 */
public class AppLinkRouter(
    private val settings: AppSettings,
    private val outgoingShare: OutgoingShare,
    private val invites: InviteRedemption,
    private val imports: LinkedItemImports = LinkedItemImports.NOT_YET,
    private val widgetLinks: WidgetLinks = WidgetLinks.NONE,
    private val shortcuts: ShortcutLinks = ShortcutLinks.NONE,
) {
    /** On the sign-in screen (signed out, not skipped). */
    public suspend fun openOnSignIn(link: String) {
        val token = outgoingShare.incomingToken(link) ?: return
        settings.set(AppSetting.PENDING_INVITE_TOKEN, token)
    }

    /** In the app; [fromBrowser] when a web page opened it (Android's `CATEGORY_BROWSABLE`). */
    public suspend fun open(
        link: String,
        fromBrowser: Boolean = false,
    ) {
        when (val route = DeepLink.parse(link) ?: return) {
            is DeepLink.Join -> outgoingShare.incomingToken(link)?.let { invites.handleJoinToken(it) }
            // Home opens it once it's there, on the Lists tab (ContentView.swift:230-233, :608-616); a bill alert's bill is
            // stored first, for the list's screen (ClearlistApp.swift `AlertRoute`).
            is DeepLink.OpenList -> {
                route.billId?.let { settings.set(AppSetting.OPEN_BILL_ID, it) }
                // A Now and next tap also names the trip day, which the trip's screen opens once (ContentView.swift, M9a §2.8).
                route.tripDay?.let { settings.set(AppSetting.OPEN_TRIP_DAY, it) }
                // A payment alert's payment, stored before the list too (holiday plan M8 §9.10; ClearlistApp.swift AlertRoute.store).
                route.settlementId?.let { settings.set(AppSetting.OPEN_SETTLEMENT_ID, it) }
                settings.set(AppSetting.OPEN_LIST_ID, route.listId)
            }
            // The widget links (docs/widgets/DESIGN.md W21). A web page can't ask for any of them, as with shortcuts.
            is DeepLink.Widget -> if (!fromBrowser) openWidgetLink(route)
            is DeepLink.AddItems -> imports.addItems(route)
            is DeepLink.Recipe -> imports.importRecipe(route)
            is DeepLink.Shortcut -> if (!fromBrowser) shortcuts.run(route)
        }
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

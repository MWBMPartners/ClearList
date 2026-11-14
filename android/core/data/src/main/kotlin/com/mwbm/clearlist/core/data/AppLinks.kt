package com.mwbm.clearlist.core.data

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

/** Why a join didn't happen, for the app to show as "Couldn't Join List" (ContentView.swift:198-205). */
public sealed interface JoinNotice {
    /** Signed out: the invite waits for sign-in (ContentView.swift:687-692). */
    public data object SignInToJoin : JoinNotice

    /**
     * The join failed (ContentView.swift:710-712): [message] is iOS's `error.localizedDescription`, the server's or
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
 * `redeemPendingInviteIfPossible`, ContentView.swift:680-723). Signed out, the token waits in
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

    /** An invite opened in the app (ContentView.swift:682-695). */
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

    /** At launch, an invite captured before sign-in (ContentView.swift:716-723). */
    public suspend fun redeemPendingIfPossible() {
        if (!auth.isAuthenticated) return
        val token = settings[AppSetting.PENDING_INVITE_TOKEN].takeIf { it.isNotEmpty() } ?: return
        settings.set(AppSetting.PENDING_INVITE_TOKEN, "")
        engine.configure()
        redeem(token)
    }

    /** The name prompt (when needed), then the join; the list opens on success (ContentView.swift:697-714). */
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
 * What adding items from a link and importing a shared recipe do (ContentView.swift:725-817): [ListLinkImports] adds a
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
 * (ClearlistApp.swift:194-205); in the app every route is handled (ContentView.swift:661-678). An invite this device
 * is sending ([OutgoingShare]) is never taken as a join. A shortcut ([DeepLink.Shortcut], a launcher shortcut or an
 * App Action) runs one of iOS's App Intents through [shortcuts], unless a web page opened it: iOS's intents can't be
 * run from a page, so one that asks to read or change the lists that way does nothing.
 */
public class AppLinkRouter(
    private val settings: AppSettings,
    private val outgoingShare: OutgoingShare,
    private val invites: InviteRedemption,
    private val imports: LinkedItemImports = LinkedItemImports.NOT_YET,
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
            // Home opens it once it's there, on the Lists tab (ContentView.swift:188-191, :760-766); a bill alert's bill is
            // stored first, for the list's screen (ClearlistApp.swift:47-51).
            is DeepLink.OpenList -> {
                route.billId?.let { settings.set(AppSetting.OPEN_BILL_ID, it) }
                // A Now and next tap also names the trip day, which the trip's screen opens once (ContentView.swift, M9a §2.8).
                route.tripDay?.let { settings.set(AppSetting.OPEN_TRIP_DAY, it) }
                // A payment alert's payment, stored before the list too (holiday plan M8 §9.10; ClearlistApp.swift AlertRoute.store).
                route.settlementId?.let { settings.set(AppSetting.OPEN_SETTLEMENT_ID, it) }
                settings.set(AppSetting.OPEN_LIST_ID, route.listId)
            }
            is DeepLink.AddItems -> imports.addItems(route)
            is DeepLink.Recipe -> imports.importRecipe(route)
            is DeepLink.Shortcut -> if (!fromBrowser) shortcuts.run(route)
        }
    }
}

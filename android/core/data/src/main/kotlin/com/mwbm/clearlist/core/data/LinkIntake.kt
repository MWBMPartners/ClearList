package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import java.io.IOException

/**
 * The words on the confirmation sheet, the same on Android and iOS. Cancel is the escape: nothing is written until
 * Confirm. [DisplayNamePrompt] is a different sheet and is not this confirmation.
 */
public object LinkConfirmationCopy {
    public const val CONFIRM: String = "Confirm"
    public const val CANCEL: String = "Cancel"

    /** Signed out: the invite is kept, and it is not joined until the person confirms after signing in. */
    public const val SIGN_IN_TO_JOIN: String =
        "Sign in to join this shared list — open Settings → Account to sign in. You'll be asked to confirm before you join."

    public fun addItems(
        count: Int,
        listName: String?,
        recipe: String?,
    ): String {
        val list = listName?.trim()?.takeIf { it.isNotEmpty() } ?: "this list"
        val noun = if (count == 1) "item" else "items"
        val recipeName = recipe?.trim()?.takeIf { it.isNotEmpty() }
        val from = if (recipeName == null) "" else " from $recipeName"
        return "Add $count $noun$from to $list"
    }

    public fun join(
        listName: String? = null,
        sharedBy: String? = null,
    ): String {
        val list = listName?.trim()?.takeIf { it.isNotEmpty() }
        val by = sharedBy?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            list != null && by != null -> "Join list $list shared by $by"
            list != null -> "Join list $list"
            else -> "Join this shared list"
        }
    }

    public fun recipe(): String = "Import this shared recipe"

    public fun shortcut(title: String): String = "Run the $title shortcut"
}

/**
 * A link that would write (insert items, import a recipe, join or redeem a list, run a shortcut). It is shown and
 * not performed until Confirm. The AI & Automation switches do not skip it.
 */
public sealed interface PendingLinkAction {
    public val summary: String

    public data class Join(
        val token: String,
        override val summary: String,
    ) : PendingLinkAction

    public data class AddItems(
        val link: DeepLink.AddItems,
        override val summary: String,
    ) : PendingLinkAction

    public data class Recipe(
        val link: DeepLink.Recipe,
        override val summary: String,
    ) : PendingLinkAction

    public data class Shortcut(
        val link: DeepLink.Shortcut,
        override val summary: String,
    ) : PendingLinkAction
}

/** What one link asks for. A write is [Pending]. Opening a list is not a write. */
public sealed interface LinkDecision {
    public data class OpenList(
        val link: DeepLink.OpenList,
    ) : LinkDecision

    public data class Pending(
        val action: PendingLinkAction,
    ) : LinkDecision

    /** A widget link. It navigates. It does not write. */
    public data class Widget(
        val route: DeepLink.Widget,
    ) : LinkDecision
}

/**
 * [BookingInboxStore.EXTRA_ID] after the same check the inbox uses for a file name. Anything else is [Rejected] and
 * is not opened. Navigation only: confirming it is not required.
 */
public sealed interface BookingIntake {
    public data object Absent : BookingIntake

    public data class Open(
        val id: String,
    ) : BookingIntake

    public data object Rejected : BookingIntake
}

/** The list name a confirmation can show ("Add 12 items to Groceries"). Unknown names read as "this list". */
public fun interface LinkListNames {
    public suspend fun name(listId: String): String?

    public companion object {
        public val UNKNOWN: LinkListNames = LinkListNames { null }
    }
}

/** The visible, writable copy's name (the same copy [ListLinkImports] would add to). */
public class VisibleListNames(
    private val store: ListStore,
    private val auth: AuthClient,
) : LinkListNames {
    override suspend fun name(listId: String): String? {
        val id = Ids.parse(listId) ?: return null
        return try {
            store
                .copies(id)
                .sortedBy { if (it.isSharedRemotely) 0 else 1 }
                .firstOrNull { it.isVisible(auth.accountScope) && !it.isSharedViewer }
                ?.name
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (_: IOException) {
            null
        }
    }
}

/**
 * One parser for a link that opened the app, and for [BookingInboxStore.EXTRA_ID]. A malformed or unknown link is
 * null. A shortcut a web page opened is null: iOS's intents can't be run from a page. A shortcut the app doesn't
 * know, or that omits a parameter it requires, is null. Join tokens are https only ([com.mwbm.clearlist.core.network.ShareLinks.joinToken]).
 * The AI & Automation setting is not an input.
 */
public object LinkIntake {
    public fun decide(
        link: String,
        fromBrowser: Boolean = false,
        isSuppressed: (String) -> Boolean = { false },
    ): LinkDecision? {
        val route = DeepLink.parse(link) ?: return null
        return when (route) {
            is DeepLink.Join ->
                if (isSuppressed(route.token)) {
                    null
                } else {
                    LinkDecision.Pending(PendingLinkAction.Join(route.token, LinkConfirmationCopy.join()))
                }
            is DeepLink.OpenList -> LinkDecision.OpenList(route)
            is DeepLink.Widget -> LinkDecision.Widget(route)
            is DeepLink.AddItems ->
                LinkDecision.Pending(
                    PendingLinkAction.AddItems(
                        route,
                        LinkConfirmationCopy.addItems(route.items.size, null, route.recipe),
                    ),
                )
            is DeepLink.Recipe -> LinkDecision.Pending(PendingLinkAction.Recipe(route, LinkConfirmationCopy.recipe()))
            is DeepLink.Shortcut -> {
                if (fromBrowser) {
                    null
                } else {
                    AppIntentRequest.of(route)?.let { request ->
                        LinkDecision.Pending(
                            PendingLinkAction.Shortcut(route, LinkConfirmationCopy.shortcut(request.intent.title)),
                        )
                    }
                }
            }
        }
    }

    /** [present] is whether the extra was on the intent. A missing extra is [BookingIntake.Absent], not a rejection. */
    public fun booking(
        raw: String?,
        present: Boolean,
    ): BookingIntake {
        if (!present) return BookingIntake.Absent
        val id = raw?.takeIf { BOOKING_ID.matches(it) } ?: return BookingIntake.Rejected
        return BookingIntake.Open(id)
    }

    /** A lowercase UUID, the inbox file name ([BookingInboxStore] writes). Upper case, a path, or other text is not one. */
    private val BOOKING_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ShareRole

/**
 * What the Groups tab offers for a group, and what it says before leaving or archiving one (ClearList V2 G7; iOS
 * `GroupActionRules`, UtilitiesGroupActions.swift). Permissions are V1's: a view-only member changes nothing; who may manage
 * members and transfer ownership is the People sheet's. Words are OWNER REVIEW.
 */
public object GroupActionRules {
    public enum class Action { COLOUR, RENAME, PEOPLE, ARCHIVE, LEAVE, DELETE }

    /** [isAdmin]: the owner or a delegated admin. [membershipAvailable] false: an owner can't leave, there being no hand-over. */
    public fun actions(
        isShared: Boolean,
        role: ShareRole?,
        isAdmin: Boolean,
        membershipAvailable: Boolean?,
    ): List<Action> {
        val revoked = isShared && role == ShareRole.REVOKED
        val viewer = isShared && (role == ShareRole.VIEWER || revoked)
        return buildList {
            if (!viewer) addAll(listOf(Action.COLOUR, Action.RENAME))
            if (!revoked && (!isShared || role == ShareRole.OWNER || isAdmin)) add(Action.PEOPLE)
            if (!viewer || revoked) add(Action.ARCHIVE)
            if (isShared && !revoked && (role != ShareRole.OWNER || membershipAvailable != false)) add(Action.LEAVE)
            if (!isShared || role == ShareRole.OWNER) add(Action.DELETE)
        }
    }

    public fun archiveMessage(isShared: Boolean): String =
        "Its lists go to the Archive with it and come back when you restore it. Nothing is deleted." +
            if (isShared) " This is only for you: everyone else keeps using the folder." else ""

    /** [isShared]: a list in the folder is shared. */
    public fun deleteMessage(isShared: Boolean): String =
        "Lists you keep go back to the Lists tab." +
            if (isShared) " Deleting a shared list stops sharing it if it's yours, and leaves it if it isn't." else ""

    public const val MEMBER_LEAVE_MESSAGE: String =
        "The folder and the lists you have through it are removed from this device. Lists shared with you on their own stay. " +
            "Everyone else keeps them all."

    public fun ownerLeaveMessage(successor: String): String =
        "$successor will become the owner. The folder and its lists are removed from this device, and everyone else keeps them. " +
            "Invite links you've sent will stop working."

    /** The owner who is the only person in the group: there is nobody to leave it to. */
    public const val SOLE_OWNER_MESSAGE: String =
        "You're the only person in this folder, so there is nobody to leave it to. You can delete the folder and keep its lists."

    public const val OWNER_CANT_LEAVE: String = "You own this folder. To stop sharing it, open People and Sharing."
    public const val CHECK_CONNECTION: String = "Check your connection and try again."
}

/** Whether a search of Lists is looking for Insights, where V2 has no Analytics tab (iOS `InsightsSearch`, UtilitiesShellTab.swift). */
public object InsightsSearch {
    private val words = listOf("insights", "analytics", "spending", "budget", "receipts", "prices")

    public fun matches(query: String): Boolean {
        val typed = query.trim().lowercase()
        return typed.length >= 3 && words.any { it.startsWith(typed) }
    }
}

/** The field's text while dictating: what was there, then what has been heard (iOS `DictationText`). */
public object DictationText {
    public fun join(
        before: String,
        heard: String,
    ): String {
        val first = before.trim()
        val then = heard.trim()
        return when {
            then.isEmpty() -> first
            first.isEmpty() -> then
            else -> "$first, $then"
        }
    }
}

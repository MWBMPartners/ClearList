package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ListItem
import java.text.BreakIterator

/** Someone an item can be given to (iOS `AssignablePerson`, `ServicesListAssignments.swift`). */
public data class AssignablePerson(
    val name: String,
    /** A shared-list member's account (lowercased); null for someone without the app. */
    val userId: String? = null,
    val colorHex: String,
    val isMe: Boolean = false,
) {
    val id: String get() = key(name, userId)

    /** "You" for the current user, otherwise their name. */
    val displayName: String get() = if (isMe) "You" else name

    /** The first character (grapheme) of the trimmed name, upper-cased; "?" without one. */
    val initial: String get() {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val clusters = BreakIterator.getCharacterInstance().apply { setText(trimmed) }
        return trimmed.substring(0, clusters.next()).uppercase()
    }

    public companion object {
        /** Identity: the account when there is one, else the name ignoring case and surrounding space. */
        public fun key(
            name: String?,
            userId: String?,
        ): String = if (!userId.isNullOrEmpty()) "u:" + userId.lowercase() else "n:" + name.orEmpty().trim().lowercase()
    }
}

/** The [AssignablePerson.id] this item is given to; null when nobody has it. */
public val ListItem.assigneeKey: String?
    get() = if (assignedTo == null && assignedToUserId == null) null else AssignablePerson.key(assignedTo, assignedToUserId)

/** The item given to [person] (null: to nobody), with the name trimmed and bounded and the account lowercased. */
public fun ListItem.assigned(person: AssignablePerson?): ListItem =
    copy(
        assignedTo = person?.let { ServerBounds.text(it.name.trim(), ServerBounds.DISPLAY_NAME_LENGTH) },
        assignedToUserId = person?.userId?.lowercase(),
    )

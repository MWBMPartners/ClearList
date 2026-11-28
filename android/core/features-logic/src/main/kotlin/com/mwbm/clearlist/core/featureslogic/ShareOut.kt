package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import java.util.UUID

/**
 * What the Share Out sheet shows and gives out (iOS `ShareOutSheet`, ViewsShareOutSheet.swift:24-41, 113-237): who's
 * helping (everyone the list's items can go to, less those the user has left out), how ([strategy]), whether what
 * people already have stays theirs ([keepsClaims]), the [plan] and its [preview]. Only the open items are shared out;
 * with fewer than two helping there's no plan.
 */
public class ShareOut private constructor(
    /** The person cards: everyone items can go to, the user first (iOS `people`). */
    public val people: List<AssignablePerson>,
    /** The ids of the people the user has left out (iOS `deselectedIDs`). */
    public val deselected: Set<String>,
    public val strategy: ShareOutStrategy,
    public val keepsClaims: Boolean,
    /** The list's open items, each once (iOS `openItems`). */
    public val openItems: List<ListItem>,
) {
    /** Who's helping: everyone not left out (iOS `helpers`). */
    public val helpers: List<AssignablePerson> = people.filter { it.id !in deselected }

    /** Open items someone already has (iOS `claimedItems`). */
    public val claimedItems: List<ListItem> = openItems.filter { it.assigneeKey != null }

    /** What's given out: the open items nobody has, or every open item when claims aren't kept (iOS `itemsToShare`). */
    public val itemsToShare: List<ListItem> = if (keepsClaims) openItems.filter { it.assigneeKey == null } else openItems

    /** "Choose at least two people.": fewer than two are helping, so How, Keep and the preview don't show. */
    public val needsMorePeople: Boolean get() = helpers.size < 2

    /** Who gets each item given out (iOS `plan`): empty with fewer than two helping. */
    public val plan: Map<UUID, AssignablePerson> =
        if (helpers.size < 2) {
            emptyMap()
        } else {
            ListAssignments.shareOut(
                itemsToShare,
                helpers,
                kept = if (keepsClaims) claimedItems else emptyList(),
                strategy = strategy,
                // iOS divides by the list's manual store layout, else the default order, never a learned route; lists
                // have no manual layout on Android (STATUS M5b).
                aisleOrder = ShoppingItemOrdering.preferredOrder(null, null),
            )
        }

    /** "Keep what people already have" shows once anything open is someone's. */
    public val showsKeepClaims: Boolean get() = claimedItems.isNotEmpty()

    /** One row per helper: what the plan gives them and how many they keep (iOS `previewSection`). */
    public val preview: List<Row> =
        helpers.map { person ->
            Row(
                person,
                itemsToShare.filter { plan[it.id]?.id == person.id },
                if (keepsClaims) claimedItems.count { it.assigneeKey == person.id } else 0,
            )
        }

    /** Whether [person]'s card is chosen. */
    public fun isHelping(person: AssignablePerson): Boolean = person.id !in deselected

    /** The people left out once [person]'s card is tapped: chosen cards are left out, left-out ones chosen again. */
    public fun toggled(person: AssignablePerson): Set<String> = if (isHelping(person)) deselected + person.id else deselected - person.id

    /** A helper's preview row: [items] the plan gives them, and [kept], how many they already have and keep. */
    public data class Row(
        val person: AssignablePerson,
        val items: List<ListItem>,
        val kept: Int,
    ) {
        /** The first eight items' emoji, as iOS writes them (each item's own, even an empty one). */
        val emojis: String get() = items.take(PREVIEW_EMOJI).joinToString(" ") { it.emoji }
    }

    public companion object {
        /** iOS shows the first eight items' emoji on a preview row. */
        public const val PREVIEW_EMOJI: Int = 8

        /**
         * The sheet for a list's [items] (as stored; each id once) and the [people] its items can go to, with the user's
         * choices: those left out, how, and whether claims are kept (iOS starts with everyone, By Aisle and true).
         */
        public fun of(
            items: List<ListItem>,
            people: List<AssignablePerson>,
            deselected: Set<String> = emptySet(),
            strategy: ShareOutStrategy = ShareOutStrategy.BY_CATEGORY,
            keepsClaims: Boolean = true,
        ): ShareOut =
            // What Share Out divides: each item still to get once, never a collected or crossed-out one (ViewsShareOutSheet.swift:35-39).
            ShareOut(people, deselected, strategy, keepsClaims, ListDetail.uniqueById(items).filter { it.isOpen })
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.SwiftText

/**
 * What iOS's Siri and Shortcuts intents share (AppIntentsGroceryHelpers.swift, and `ClearlistLocalAPI.bestMatch` and
 * `checkOff`, ServicesClearlistAPI.swift:44-68): finding a list among the widget's snapshots, splitting spoken item
 * names, the words of a spoken reply, and matching a spoken name to an item. Android's App Actions and launcher
 * shortcuts run the same intents in the app's process (`ClearlistIntents` in `:core:data`), over the lists the
 * widget reads ([WidgetData]) where iOS reads its App Group snapshots.
 */
public object AppIntentHelpers {
    /**
     * The grocery intents' list ([WidgetListSnapshot.primary]); writes pass [writable] so they never target a list the
     * user can only view (iOS `grocerySnapshot(writable:)`).
     */
    public fun grocerySnapshot(
        data: WidgetData,
        writable: Boolean = false,
    ): WidgetListSnapshot =
        WidgetListSnapshot.primary(data.lists, data.groceryId, writable)
            ?: throw if (data.lists.isEmpty()) ClearlistIntentError.NoGroceryList() else ClearlistIntentError.NoWritableList()

    /**
     * The list named [query]: a case-insensitive exact match first, then the first name containing it; [writable] skips
     * view-only lists, for intents that change the list (iOS `listSnapshot(named:writable:in:)`).
     */
    public fun listSnapshot(
        query: String,
        snapshots: List<WidgetListSnapshot>,
        writable: Boolean = false,
    ): WidgetListSnapshot {
        val lists = if (writable) snapshots.filter { it.allowsChanges } else snapshots
        return lists.firstOrNull { it.name.equals(query, ignoreCase = true) }
            ?: lists.firstOrNull { containsIgnoringCase(it.name, query) }
            ?: throw ClearlistIntentError.ListNotFound(query, lists.map { "${it.emoji} ${it.name}" })
    }

    /**
     * Item names from an intent's parameter, split by the same rule as in-app voice input ("milk and eggs; bread, also
     * jam" is four items), trimmed, blanks dropped (iOS `splitItemNames`).
     */
    public fun splitItemNames(text: String?): List<String> = ItemNameSplitting.names(text.orEmpty())

    /**
     * A whole number to say, rounded toward zero, that never traps (iOS `spokenInt`, whose `Int` is 64 bits): NaN reads
     * as 0 and anything beyond a [Long] as its largest or smallest, which is what Kotlin's conversion does.
     */
    public fun spokenInt(value: Double): Long = value.toLong()

    /**
     * Names for a reply: all of them up to 10, otherwise the first 10 "and N more" (iOS `spokenList`). [join] is the
     * locale's list (iOS `ListFormatter.localizedString(byJoining:)`; the app passes Android's ICU `ListFormatter`, the
     * same CLDR patterns).
     */
    public fun spokenList(
        names: List<String>,
        join: (List<String>) -> String = ::englishList,
    ): String = if (names.size <= 10) join(names) else "${join(names.take(10))}, and ${names.size - 10} more"

    /** CLDR's English list ("milk, eggs, and bread"), for where no locale's list is given (the JVM's tests). */
    public fun englishList(names: List<String>): String =
        when (names.size) {
            0 -> ""
            1 -> names[0]
            2 -> "${names[0]} and ${names[1]}"
            else -> "${names.dropLast(1).joinToString(", ")}, and ${names.last()}"
        }

    /**
     * The item a spoken [name] means: case-insensitive exact name, then prefix, then contains; a blank name matches
     * nothing (iOS `ClearlistLocalAPI.bestMatch(for:in:)`).
     */
    public fun bestMatch(
        name: String,
        items: List<WidgetItemSnapshot>,
    ): WidgetItemSnapshot? {
        val target = SwiftText.trimmed(name.lowercase())
        if (target.isEmpty()) return null
        return items.firstOrNull { it.name.lowercase() == target }
            ?: items.firstOrNull { it.name.lowercase().startsWith(target) }
            ?: items.firstOrNull { containsIgnoringCase(it.name, target) }
    }

    /**
     * The best unchecked match on [list] for each of [names], aligned with them (null where nothing matched); an item
     * taken by an earlier name is never matched twice (iOS `ClearlistLocalAPI.checkOff(_:in:)`). Throws
     * [AppGroupInboxError.ReadOnly] for a list the user can't change, before anything is written.
     */
    public fun checkOffMatches(
        names: List<String>,
        list: WidgetListSnapshot,
    ): List<WidgetItemSnapshot?> {
        if (!list.allowsChanges) throw AppGroupInboxError.ReadOnly()
        val unchecked = list.items.filter { !it.isChecked }.toMutableList()
        return names.map { name -> bestMatch(name, unchecked)?.also { match -> unchecked.removeAll { it.id == match.id } } }
    }

    /** Foundation's `localizedCaseInsensitiveContains`, which finds no empty string (Kotlin's `contains` finds one everywhere). */
    private fun containsIgnoringCase(
        text: String,
        other: String,
    ): Boolean = other.isNotEmpty() && text.contains(other, ignoreCase = true)
}

/** Why an intent couldn't run (iOS `ClearlistIntentError`), in iOS's words. */
public sealed class ClearlistIntentError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class NoGroceryList : ClearlistIntentError("No grocery list found. Open ClearList first to sync your lists.")

    public class NoWritableList :
        ClearlistIntentError("Your lists are view-only, so nothing was changed. Open ClearList to refresh your access.")

    public class NoItems : ClearlistIntentError("No item names were provided.")

    public class TooManyItems : ClearlistIntentError("That's too many items to change at once.")

    public class ListNotFound(
        public val name: String,
        public val available: List<String>,
    ) : ClearlistIntentError(
            "No list named '$name' found. " +
                if (available.isEmpty()) "Open ClearList first to sync your lists." else "Available: ${available.joinToString(", ")}",
        )
}

/**
 * Why a change from an intent wasn't made (iOS `AppGroupInboxError`, UtilitiesAppGroup.swift:703-714): the two that
 * apply in the app's own process, where there's no inbox to be unavailable, corrupt or from a newer version.
 */
public sealed class AppGroupInboxError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class AccountChanged : AppGroupInboxError("Your ClearList account changed. Reopen this action and try again.")

    public class ReadOnly : AppGroupInboxError("This list is read-only. Open ClearList to refresh your access.")
}

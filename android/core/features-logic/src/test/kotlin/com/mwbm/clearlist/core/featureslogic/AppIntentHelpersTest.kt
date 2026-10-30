package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The helpers iOS's Siri and Shortcuts intents share, which Android's App Actions and launcher shortcuts run too: ports
 * of iOS Cycle2IntentTests (check-off matching, list lookup, parsing and speech), Round2CompanionTests'
 * `siriSplitsItemsLikeInAppVoice` and `spokenNumbersNeverTrap`, and Cycle1CompanionTests' `writesNeverTargetAViewOnlyList`.
 */
class AppIntentHelpersTest {
    private fun item(
        name: String,
        checked: Boolean = false,
    ) = WidgetItemSnapshot(id = name, name = name, emoji = "🛒", quantity = 1.0, unit = "each", isChecked = checked)

    private fun list(
        name: String,
        readOnly: Boolean? = false,
        pinned: Boolean = false,
        items: List<WidgetItemSnapshot> = emptyList(),
    ) = WidgetListSnapshot(
        id = name,
        name = name,
        emoji = "🛒",
        accentColorHex = "#34C759",
        isPinned = pinned,
        items = items,
        accountScope = "alice",
        isReadOnly = readOnly,
    )

    /** CLDR's English list ("a, b, and c"), as iOS's `ListFormatter` joins in an English locale. */
    private val english: (List<String>) -> String = AppIntentHelpers::englishList

    // Check-off matching

    @Test
    fun `spoken name matches exact then prefix then contains`() {
        val items = listOf(item("Milk chocolate"), item("Oat milk"), item("Milk"))
        assertEquals("Milk", AppIntentHelpers.bestMatch("milk", items)?.name)
        assertEquals("Milk chocolate", AppIntentHelpers.bestMatch("MILK C", items)?.name)
        assertEquals("Oat milk", AppIntentHelpers.bestMatch("oat", items)?.name)
        assertEquals("Milk chocolate", AppIntentHelpers.bestMatch("chocolate", items)?.name)
        assertNull(AppIntentHelpers.bestMatch("bread", items))
    }

    @Test
    fun `spoken name is trimmed and a blank name matches nothing`() {
        val items = listOf(item("Eggs"), item("Milk"))
        // Siri's rule: surrounding whitespace and newlines are ignored.
        assertEquals("Milk", AppIntentHelpers.bestMatch("  milk\n", items)?.name)
        // A blank name would prefix-match every item, so it matches none.
        assertNull(AppIntentHelpers.bestMatch(" \n ", items))
        assertNull(AppIntentHelpers.bestMatch("", items))
    }

    @Test
    fun `check off refuses a view-only list before writing`() {
        val shared = list("Shared", readOnly = true, items = listOf(item("Milk")))
        assertFailsWith<AppGroupInboxError.ReadOnly> { AppIntentHelpers.checkOffMatches(listOf("milk"), shared) }
    }

    @Test
    fun `check off matches each spoken name to an unchecked item, never one item twice`() {
        val groceries = list("Groceries", items = listOf(item("Milk", checked = true), item("Oat milk"), item("Eggs")))
        val matches = AppIntentHelpers.checkOffMatches(listOf("milk", "milk", "eggs", "bread"), groceries)
        // The ticked Milk isn't a candidate; the first "milk" takes Oat milk, so the second finds nothing.
        assertEquals(listOf("Oat milk", null, "Eggs", null), matches.map { it?.name })
    }

    // List lookup by name

    @Test
    fun `list lookup prefers an exact name then a containing name`() {
        val lists = listOf(list("Weekly Groceries"), list("Groceries"))
        assertEquals("Groceries", AppIntentHelpers.listSnapshot("groceries", lists).name)
        assertEquals("Weekly Groceries", AppIntentHelpers.listSnapshot("week", lists).name)
    }

    @Test
    fun `writing intents only find lists the user can change`() {
        val lists = listOf(list("Groceries", readOnly = true), list("My Groceries"), list("Legacy", readOnly = null))
        assertEquals("Groceries", AppIntentHelpers.listSnapshot("groceries", lists).name)
        assertEquals("My Groceries", AppIntentHelpers.listSnapshot("groceries", lists, writable = true).name)
        assertFailsWith<ClearlistIntentError> { AppIntentHelpers.listSnapshot("legacy", lists, writable = true) }
    }

    @Test
    fun `missing list names the available ones`() {
        val lists = listOf(list("Groceries"), list("Packing"))
        val error = assertFailsWith<ClearlistIntentError.ListNotFound> { AppIntentHelpers.listSnapshot("gifts", lists) }
        assertEquals("No list named 'gifts' found. Available: 🛒 Groceries, 🛒 Packing", error.message)
        assertEquals(
            "No list named 'gifts' found. Open Clearlist first to sync your lists.",
            ClearlistIntentError.ListNotFound("gifts", emptyList()).message,
        )
    }

    @Test
    fun `an empty name contains nowhere, as Foundation's localizedCaseInsensitiveContains finds no empty string`() {
        val error = assertFailsWith<ClearlistIntentError.ListNotFound> { AppIntentHelpers.listSnapshot("", listOf(list("Groceries"))) }
        assertEquals("No list named '' found. Available: 🛒 Groceries", error.message)
    }

    // The grocery list

    @Test
    fun `the grocery intents' list is the primary one, and its absence says why`() {
        val mine = list("Mine")
        val grocery = list("Groceries")
        val shared = list("Shared", readOnly = true, pinned = true)
        assertEquals("Groceries", AppIntentHelpers.grocerySnapshot(WidgetData(listOf(shared, mine, grocery), "Groceries")).name)
        assertEquals("Shared", AppIntentHelpers.grocerySnapshot(WidgetData(listOf(shared, mine), "")).name)
        assertEquals("Mine", AppIntentHelpers.grocerySnapshot(WidgetData(listOf(shared, mine), ""), writable = true).name)
        val none = assertFailsWith<ClearlistIntentError.NoGroceryList> { AppIntentHelpers.grocerySnapshot(WidgetData.EMPTY) }
        assertEquals("No grocery list found. Open Clearlist first to sync your lists.", none.message)
        val viewOnly =
            assertFailsWith<ClearlistIntentError.NoWritableList> {
                AppIntentHelpers.grocerySnapshot(WidgetData(listOf(shared), ""), writable = true)
            }
        assertEquals("Your lists are view-only, so nothing was changed. Open Clearlist to refresh your access.", viewOnly.message)
    }

    /** Cycle1CompanionTests `writesNeverTargetAViewOnlyList`. */
    @Test
    fun `writes never target a view-only list`() {
        val lists = listOf(list("shared", pinned = true, readOnly = true), list("legacy", readOnly = null), list("mine"))
        assertEquals("shared", WidgetListSnapshot.primary(lists, "shared")?.id)
        assertEquals("mine", WidgetListSnapshot.primary(lists, "shared", writable = true)?.id)
        assertNull(
            WidgetListSnapshot.primary(listOf(list("shared", readOnly = true), list("legacy", readOnly = null)), "shared", writable = true),
        )
    }

    // Parsing & speech

    @Test
    fun `item names use one trimming rule`() {
        assertEquals(listOf("milk", "eggs", "bread"), AppIntentHelpers.splitItemNames(" milk, eggs ,\nbread\n,, "))
        assertTrue(AppIntentHelpers.splitItemNames(null).isEmpty())
        assertTrue(AppIntentHelpers.splitItemNames(" , \n").isEmpty())
    }

    /** Round2CompanionTests `siriSplitsItemsLikeInAppVoice`. */
    @Test
    fun `siri splits items like in-app voice`() {
        assertEquals(listOf("milk", "eggs", "bread", "jam"), AppIntentHelpers.splitItemNames("milk and eggs; bread, also jam"))
        assertEquals(listOf("Milk", "eggs"), AppIntentHelpers.splitItemNames("Milk AND eggs"))
        assertEquals(listOf("bananas", "apples"), AppIntentHelpers.splitItemNames("bananas\napples"))
        assertEquals(listOf("milk", "eggs", "bread"), AppIntentHelpers.splitItemNames(" milk, eggs ,\nbread\n,, "))
        // "and" only splits as a word.
        assertEquals(listOf("candy"), AppIntentHelpers.splitItemNames("candy"))
        assertTrue(AppIntentHelpers.splitItemNames(null).isEmpty())
        for (phrase in listOf("milk and eggs", "bread; butter, jam also honey", "Milk AND Eggs", "tea", " , ")) {
            assertEquals(ItemNameSplitting.names(phrase), AppIntentHelpers.splitItemNames(phrase), phrase)
        }
    }

    @Test
    fun `spoken list caps at ten names`() {
        val three = listOf("a", "b", "c")
        assertEquals(english(three), AppIntentHelpers.spokenList(three, english))
        val twelve = (1..12).map { "item$it" }
        val spoken = AppIntentHelpers.spokenList(twelve, english)
        assertEquals("${english(twelve.take(10))}, and 2 more", spoken)
        assertFalse("item11" in spoken)
    }

    @Test
    fun `the English list joins as CLDR's English does`() {
        assertEquals("", AppIntentHelpers.englishList(emptyList()))
        assertEquals("milk", AppIntentHelpers.englishList(listOf("milk")))
        assertEquals("milk and eggs", AppIntentHelpers.englishList(listOf("milk", "eggs")))
        assertEquals("milk, eggs, and bread", AppIntentHelpers.englishList(listOf("milk", "eggs", "bread")))
    }

    /** Round2CompanionTests `spokenNumbersNeverTrap`. */
    @Test
    fun `spoken numbers never trap`() {
        assertEquals(0L, AppIntentHelpers.spokenInt(Double.NaN))
        assertEquals(Long.MAX_VALUE, AppIntentHelpers.spokenInt(Double.POSITIVE_INFINITY))
        assertEquals(Long.MIN_VALUE, AppIntentHelpers.spokenInt(Double.NEGATIVE_INFINITY))
        assertEquals(Long.MAX_VALUE, AppIntentHelpers.spokenInt(1e300))
        assertEquals(Long.MIN_VALUE, AppIntentHelpers.spokenInt(-1e300))
        assertEquals(2L, AppIntentHelpers.spokenInt(2.9))
        assertEquals(-2L, AppIntentHelpers.spokenInt(-2.9))
    }

    @Test
    fun `the inbox's refusals say what iOS says`() {
        assertEquals("Your Clearlist account changed. Reopen this action and try again.", AppGroupInboxError.AccountChanged().message)
        assertEquals("This list is read-only. Open Clearlist to refresh your access.", AppGroupInboxError.ReadOnly().message)
        assertEquals("No item names were provided.", ClearlistIntentError.NoItems().message)
    }
}

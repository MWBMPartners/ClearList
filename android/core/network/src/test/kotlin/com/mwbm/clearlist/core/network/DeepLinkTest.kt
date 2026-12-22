package com.mwbm.clearlist.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The links iOS `ContentView.handleDeepLink` routes (ContentView.swift `handleDeepLink` and the link handlers after it), read as iOS reads them. */
class DeepLinkTest {
    @Test
    fun `invites from the site and the custom scheme are joins`() {
        assertEquals(DeepLink.Join("abc123"), DeepLink.parse("clearlist://joinList?token=abc123"))
        assertEquals(DeepLink.Join("abc123"), DeepLink.parse("https://clearl1st.mwbm.io/join?token=abc123"))
        assertEquals(DeepLink.Join("abc"), DeepLink.parse("https://clearl1st.mwbm.io/join/extra?token=abc"))
        // A join link without a token is nothing at all.
        assertNull(DeepLink.parse("clearlist://joinList"))
        assertNull(DeepLink.parse("https://clearl1st.mwbm.io/join"))
        assertNull(DeepLink.parse("https://clearl1st.mwbm.io/get"))
    }

    @Test
    fun `a widget tap opens its list, by the id as the link spells it`() {
        val id = "0C3D5E2A-6F1B-4C11-9A7E-2B4D6F8A0C1E"
        assertEquals(DeepLink.OpenList(id), DeepLink.parse("clearlist://list?id=$id"))
        assertEquals(DeepLink.OpenList("not-a-uuid"), DeepLink.parse("CLEARLIST://LIST?id=not-a-uuid"))
        assertNull(DeepLink.parse("clearlist://list"))
        assertNull(DeepLink.parse("clearlist://list?id="))
        assertNull(DeepLink.parse("clearlist://list?ID=x"))
    }

    @Test
    fun `a trip day link names its stop and day`() {
        val list = "11111111-2222-3333-4444-555555555555"
        val stop = "66666666-7777-8888-9999-AAAAAAAAAAAA"
        assertEquals(
            DeepLink.OpenList(list, null, "66666666-7777-8888-9999-aaaaaaaaaaaa|2026-06-02"),
            DeepLink.parse("clearlist://list?id=$list&stop=$stop&day=2026-06-02"),
        )
        // A stop that isn't a UUID, a day that isn't a date or one that doesn't exist, or half of the pair: just the list.
        for (query in listOf(
            "stop=nope&day=2026-06-02",
            "stop=$stop&day=2026-02-30",
            "stop=$stop&day=26-06-02",
            "stop=$stop",
            "day=2026-06-02",
        )) {
            assertEquals(DeepLink.OpenList(list), DeepLink.parse("clearlist://list?id=$list&$query"), query)
        }
        // A bill alert and a trip day are independent.
        val bill = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        assertEquals(
            DeepLink.OpenList(list, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", "66666666-7777-8888-9999-aaaaaaaaaaaa|2026-06-02"),
            DeepLink.parse("clearlist://list?id=$list&bill=$bill&stop=$stop&day=2026-06-02"),
        )
    }

    @Test
    fun `added items are split on commas, trimmed of spaces and tabs, blanks dropped`() {
        assertEquals(
            DeepLink.AddItems("L1", listOf("Milk", "Eggs", "Ice cream"), "Pancakes"),
            DeepLink.parse("clearlist://addItems?listId=L1&items=Milk,%20Eggs%09,,%20,Ice%20cream&recipe=Pancakes"),
        )
        // Line breaks aren't trimmed (Swift `.whitespaces`), and an empty recipe is none.
        assertEquals(DeepLink.AddItems("L1", listOf("Tea\n"), null), DeepLink.parse("clearlist://additems?listId=L1&items=Tea%0A&recipe="))
        // Only commas and blanks: still a link, with nothing to add (iOS still marks the list updated).
        assertEquals(DeepLink.AddItems("L1", emptyList(), null), DeepLink.parse("clearlist://addItems?listId=L1&items=,%20"))
        assertNull(DeepLink.parse("clearlist://addItems?listId=L1"))
        assertNull(DeepLink.parse("clearlist://addItems?items=Milk"))
        assertNull(DeepLink.parse("clearlist://addItems?listId=&items=Milk"))
    }

    @Test
    fun `query values decode as URLComponents does`() {
        // Plus stays a plus, the last of a repeated name wins, a bare name is an empty value.
        assertEquals(DeepLink.Recipe("a+b c"), DeepLink.parse("clearlist://recipe?code=a+b%20c"))
        assertEquals(DeepLink.Recipe("second"), DeepLink.parse("clearlist://recipe?code=first&code=second"))
        assertNull(DeepLink.parse("clearlist://recipe?code=first&code"))
        assertEquals(DeepLink.Recipe("🍝"), DeepLink.parse("clearlist://recipe?code=%F0%9F%8D%9D"))
        assertNull(DeepLink.parse("clearlist://recipe?code=%zz"))
    }

    @Test
    fun `a shortcut names an intent and its parameters, as the link spells them`() {
        assertEquals(DeepLink.Shortcut("StartShopping", emptyMap()), DeepLink.parse("clearlist://shortcut/StartShopping"))
        assertEquals(
            DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to "milk and eggs")),
            DeepLink.parse("clearlist://shortcut/AddToGroceryList?itemNames=milk%20and%20eggs"),
        )
        // Hosts in any case, the name as written (the app matches it), a trailing slash and a lone empty value kept.
        assertEquals(
            DeepLink.Shortcut("readList", mapOf("listName" to "", "days" to "5")),
            DeepLink.parse("CLEARLIST://Shortcut/readList/?listName&days=5"),
        )
        assertEquals(DeepLink.Shortcut("Pack for 🧳", emptyMap()), DeepLink.parse("clearlist://shortcut/Pack%20for%20%F0%9F%A7%B3"))
        // No intent named, or more than one: not a shortcut.
        assertNull(DeepLink.parse("clearlist://shortcut"))
        assertNull(DeepLink.parse("clearlist://shortcut/"))
        assertNull(DeepLink.parse("clearlist://shortcut/Read/List"))
        assertNull(DeepLink.parse("clearlist://shortcut/StartShopping?x=%zz"))
    }

    @Test
    fun `other links are not routes`() {
        assertNull(DeepLink.parse("clearlist://settings"))
        assertNull(DeepLink.parse("clearlist:list?id=x"))
        assertNull(DeepLink.parse("https://example.com/list?id=x"))
        assertNull(DeepLink.parse("not a link"))
        assertNull(DeepLink.parse(""))
    }
    // The widget links (docs/widgets/DESIGN.md W21), a port of iOS DeepLinkRouteTests.

    private val listId = "00000000-0000-4000-a000-0000000000a1"
    private val tripId = "00000000-0000-4000-a000-0000000000b2"
    private val planId = "00000000-0000-4000-a000-0000000000c3"

    @Test
    fun `every widget route parses`() {
        assertEquals(DeepLink.Widget.Add(listId), DeepLink.parse("clearlist://add?list=$listId"))
        assertEquals(DeepLink.Widget.Shop(listId), DeepLink.parse("clearlist://shop?list=$listId"))
        assertEquals(DeepLink.Widget.Review(listId), DeepLink.parse("clearlist://review?list=$listId"))
        assertEquals(DeepLink.Widget.Group(listId), DeepLink.parse("clearlist://group?id=$listId"))
        assertEquals(DeepLink.Widget.Scan, DeepLink.parse("clearlist://scan"))
        assertEquals(DeepLink.Widget.Inbox, DeepLink.parse("clearlist://inbox"))
        assertEquals(DeepLink.Widget.Directions(tripId, planId), DeepLink.parse("clearlist://directions?trip=$tripId&plan=$planId"))
    }

    @Test
    fun `widget ids come back lowercase and any parameter order works`() {
        assertEquals(DeepLink.Widget.Add(listId), DeepLink.parse("clearlist://add?list=${listId.uppercase()}"))
        assertEquals(
            DeepLink.Widget.Directions(tripId, planId),
            DeepLink.parse("clearlist://directions?plan=$planId&trip=$tripId&extra=1"),
        )
        assertEquals(DeepLink.Widget.Add(listId), DeepLink.parse("CLEARLIST://ADD?list=$listId"))
    }

    @Test
    fun `a widget link without its parameter or with an id that is not a UUID is no route`() {
        for (
        text in
        listOf(
            "clearlist://add",
            "clearlist://add?list=",
            "clearlist://add?list=groceries",
            "clearlist://shop?id=$listId",
            "clearlist://review?list=12345",
            "clearlist://group?list=$listId",
            "clearlist://directions?trip=$tripId",
            "clearlist://directions?plan=$planId",
            "clearlist://directions?trip=x&plan=y",
        )
        ) {
            assertNull(DeepLink.parse(text), text)
        }
    }

    @Test
    fun `other hosts and schemes are left to their own handlers`() {
        assertNull(DeepLink.parse("https://clearlist.app/add?list=$listId"))
        assertNull(DeepLink.parse("clearlist://unknown"))
        assertNull(DeepLink.parse("clearlist://"))
        assertEquals(DeepLink.OpenList(listId), DeepLink.parse("clearlist://list?id=$listId"))
    }

    @Test
    fun `ask opens the field with its words, or empty`() {
        assertEquals(DeepLink.Widget.Ask(""), DeepLink.parse("clearlist://ask"))
        assertEquals(DeepLink.Widget.Ask("What is left?"), DeepLink.parse("clearlist://ask?q=What%20is%20left%3F"))
    }

    @Test
    fun `show today opens Home`() {
        assertEquals(DeepLink.Widget.Today, DeepLink.parse("clearlist://today"))
    }
}

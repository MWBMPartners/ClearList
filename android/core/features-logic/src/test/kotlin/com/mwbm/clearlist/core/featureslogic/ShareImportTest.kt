package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.catalog.graphemePrefix
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a share brings into the app (iOS ClearlistShare: `SharedContent.load`, ShareViewController.swift:63-128, and
 * `ShareView.setupInitialState`, `detectTravelBooking`, `createTravelImport` and `selectedItemNames`, ShareView.swift).
 */
class ShareImportTest {
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val london = ZoneId.of("Europe/London")
    private val groceries = ShareList("0a1b2c3d-0000-4000-8000-000000000001", "Groceries", "acct")
    private val loml = ShareList("0a1b2c3d-0000-4000-8000-000000000002", "Things to do with the LOML", "acct")

    private fun start(
        content: SharedContent,
        lists: List<ShareList> = listOf(loml, groceries),
        groceryId: String = groceries.id,
    ) = ShareImport.start(content, lists, groceryId, now, london)

    @Test
    fun `shared text is split into items on commas and new lines, into the grocery list`() {
        val form = start(SharedContent.ofText("Milk, Eggs, Sourdough\nBananas", subject = null))
        assertEquals(listOf("Milk", "Eggs", "Sourdough", "Bananas"), form.items.map { it.name })
        assertTrue(form.items.all { it.isSelected })
        assertEquals("", form.recipeName)
        assertEquals(groceries.id, form.selectedListId)
        assertFalse(form.isTravelBooking)
        assertTrue(form.canAdd)
        // Blanks and spaces go; only commas and new lines split (not "and", as voice input does).
        assertEquals(
            listOf("Milk", "Eggs and ham"),
            start(SharedContent.ofText("Milk,, ,\r\n  Eggs and ham \n", null)).items.map { it.name },
        )
    }

    @Test
    fun `a page with its title is one item, the page's host its recipe`() {
        val content = SharedContent.ofText("https://www.bbcgoodfood.com/recipes/chicken-tikka-masala", subject = "Chicken tikka masala")
        assertEquals("Chicken tikka masala", content.title)
        assertEquals("https://www.bbcgoodfood.com/recipes/chicken-tikka-masala", content.url)
        val form = start(content)
        assertEquals(listOf("Chicken tikka masala"), form.items.map { it.name })
        assertEquals("www.bbcgoodfood.com", form.recipeName)
    }

    @Test
    fun `a link shared as text with no title is its own title, as iOS's plain text`() {
        val form = start(SharedContent.ofText("  https://example.com/pesto  ", null))
        assertEquals(listOf("  https://example.com/pesto  "), form.items.map { it.name })
        assertEquals("example.com", form.recipeName)
        assertEquals(listOf("https://example.com/pesto"), form.selectedItemNames)
    }

    @Test
    fun `only http and https text is ever a link`() {
        assertNull(SharedContent.ofText("javascript:alert(1)", null).url)
        assertNull(SharedContent.ofText("file:///etc/hosts", null).url)
        assertNull(SharedContent.ofText("clearlist://list?id=1", null).url)
        assertNull(SharedContent.ofText("https://", null).url)
        assertNull(SharedContent.ofText("Milk and eggs", null).url)
        assertEquals("HTTPS://Example.COM/a", SharedContent.ofText("HTTPS://Example.COM/a", null).url)
        assertEquals("Example.COM", SharedContent.host("HTTPS://Example.COM/a"))
        assertEquals("example.com", SharedContent.host("https://user:pw@example.com:8443/x?y#z"))
        assertEquals("::1", SharedContent.host("http://[::1]:80/"))
    }

    @Test
    fun `a shared link list takes its first web link, and the page's last path part names the item`() {
        val content =
            SharedContent.ofUriList(
                "# saved from the web\r\nftp://example.com/x\r\nhttps://example.com/recipes/lemon-drizzle-cake\r\n",
                null,
            )
        assertNull(content.title)
        assertEquals("https://example.com/recipes/lemon-drizzle-cake", content.url)
        val form = start(content)
        assertEquals(listOf("lemon drizzle cake"), form.items.map { it.name })
        assertEquals("example.com", form.recipeName)
        // With a title, the title.
        assertEquals("Lemon drizzle", ShareImport.seed(SharedContent.ofUriList("https://example.com/a", "Lemon drizzle")))
    }

    @Test
    fun `the last path part is Foundation's`() {
        assertEquals("", SharedContent.lastPathComponent("https://example.com"))
        assertEquals("/", SharedContent.lastPathComponent("https://example.com/"))
        assertEquals("y", SharedContent.lastPathComponent("https://example.com/x/y/"))
        assertEquals("a b", SharedContent.lastPathComponent("https://example.com/a%20b?q=1#top"))
        assertEquals("c+d", SharedContent.lastPathComponent("https://example.com/c+d"))
        assertEquals("100%", SharedContent.lastPathComponent("https://example.com/100%"))
    }

    @Test
    fun `nothing shared still offers one empty row`() {
        val form = start(SharedContent(null, null))
        assertEquals(listOf(""), form.items.map { it.name })
        assertFalse(form.canAdd)
    }

    @Test
    fun `long shares are capped, never splitting a character`() {
        val family = "👨‍👩‍👧"
        val text = (1..150).joinToString(",") { "Item $it" }
        assertEquals(100, start(SharedContent.ofText(text, null)).items.size)
        val long = "a".repeat(199) + family + "b"
        val one = start(SharedContent.ofText("$long,Milk", null)).items.first().name
        assertEquals(200, one.graphemeCount())
        assertTrue(one.endsWith(family))
        // A single title is cut too.
        assertEquals(
            200,
            start(SharedContent.ofText("x".repeat(500), null))
                .items
                .single()
                .name.length,
        )
        // Shared text stops at 20,000 characters.
        val huge = SharedContent.ofText("y".repeat(25_000), null)
        assertEquals(SharedContent.MAX_TEXT_LENGTH, huge.title?.length)
        assertEquals("ab", "ab$family".graphemePrefix(2))
        assertEquals("ab$family", "ab$family".graphemePrefix(3))
    }

    @Test
    fun `a booking opens the travel form, filled in, the items still seeded for Switch to Item Import`() {
        val text = "Your flight to Barcelona is confirmed. Booking reference ABC123, departing London Gatwick (LGW)."
        val form = start(SharedContent.ofText(text, null))
        assertTrue(form.isTravelBooking)
        // docs/ios-reference/share/sharetarget-travel-*: iOS reads the destination up to the full stop.
        assertEquals("Barcelona is confirmed", form.destination)
        assertEquals("city", form.tripTypeRaw)
        assertEquals(now, form.startDate)
        assertEquals(Instant.parse("2026-11-04T09:41:00Z"), form.endDate)
        assertEquals(2, form.items.size)
        assertTrue(form.canCreatePackingList)
        assertFalse(form.switchToItemImport().isTravelBooking)
        assertFalse(form.copy(destination = "").canCreatePackingList)
        assertFalse(form.copy(isAdding = true).canCreatePackingList)
        // A recipe's everyday words aren't a booking.
        assertFalse(start(SharedContent.ofText("Holiday trifle: custard, cream, sponge", null)).isTravelBooking)
    }

    @Test
    fun `the travel import ends no earlier than it starts and keeps up to 2,000 characters of the text`() {
        val text = "Hotel booking confirmed: trip to Rome. " + "x".repeat(3_000)
        val form = start(SharedContent.ofText(text, null)).copy(destination = "Rome", tripTypeRaw = "beach")
        val travel = form.copy(endDate = now.minus(Duration.ofDays(2))).travelImport(london)
        assertEquals(now, travel.startDate)
        assertEquals(now, travel.endDate)
        assertEquals("Rome", travel.destination)
        assertEquals("beach", travel.tripTypeRaw)
        // Rome in October, as TravelParsing reads it.
        assertEquals(TravelParsing.weatherRaw("Rome", 10), travel.weatherCategoryRaw)
        assertEquals(2_000, travel.rawText.length)
        assertTrue(travel.rawText.startsWith("Hotel booking confirmed"))
    }

    @Test
    fun `ticked rows with a name are added, trimmed`() {
        var form = start(SharedContent.ofText("Milk, Eggs", null))
        form = form.toggle(1).addItem()
        assertEquals(listOf(0L, 1L, 2L), form.items.map { it.key })
        assertEquals(listOf("Milk"), form.selectedItemNames)
        form = form.rename(2, "  Bread\t")
        assertEquals(listOf("Milk", "Bread"), form.selectedItemNames)
        form = form.toggle(0).toggle(2)
        assertFalse(form.canAdd)
        assertFalse(form.copy(selectedListId = "").toggle(0).canAdd)
        assertFalse(form.toggle(0).copy(isAdding = true).canAdd)
    }

    @Test
    fun `the grocery list is chosen when it's offered, else the first list`() {
        assertEquals(groceries.id, ShareImport.defaultDestination(listOf(loml, groceries), groceries.id.uppercase()))
        assertEquals(loml.id, ShareImport.defaultDestination(listOf(loml, groceries), ""))
        assertEquals(loml.id, ShareImport.defaultDestination(listOf(loml), groceries.id))
        assertEquals("", ShareImport.defaultDestination(emptyList(), groceries.id))
        assertEquals(loml.id, start(SharedContent.ofText("Milk", null)).chooseList(loml.id).selectedList?.id)
    }

    @Test
    fun `a trip's days read as iOS's compact date picker writes them`() {
        assertEquals("30 Oct 2026", ShareImport.dayText(now, london, Locale.UK))
        assertEquals("Oct 30, 2026", ShareImport.dayText(now, london, Locale.US))
        // The day where the phone is.
        assertEquals("29 Oct 2026", ShareImport.dayText(Instant.parse("2026-10-30T02:00:00Z"), ZoneId.of("America/New_York"), Locale.UK))
    }

    @Test
    fun `the trip types are iOS's, in its order`() {
        assertEquals(
            listOf("beach", "city", "business", "adventure", "ski", "camping", "roadTrip", "cruise", "family", "general"),
            ShareImport.tripTypes.map { it.raw },
        )
        assertEquals("Road Trip", ShareImport.tripTypes[6].displayName)
    }
}

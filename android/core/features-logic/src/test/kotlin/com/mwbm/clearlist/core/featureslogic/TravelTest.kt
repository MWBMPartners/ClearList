package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TripType
import com.mwbm.clearlist.core.model.WeatherCategory
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS Cycle1HomeTests (travel), Cycle3CompanionUXTests (travel
 * parsing), Round2CompanionTests (deterministic travel parsing, shared
 * bookings), Cycle1PackingListTests and Cycle2's JSON-LD recipe test, plus
 * calendar-event, duration, packing-list and recipe-field cases.
 */
class TravelTest {
    private val zone = ZoneId.of("Europe/London")

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
        second: Int = 0,
    ) = LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant()

    // Travel keyword matching

    @Test
    fun `travel keywords match whole words only`() {
        assertFalse(TravelParsing.isTravelText("Dinner with Sam")) // "inn"
        assertFalse(TravelParsing.isTravelText("Colgate order")) // "gate"
        assertFalse(TravelParsing.isTravelText("Butterfly house visit")) // "fly"
        assertFalse(TravelParsing.isTravelText("Sassy book club")) // "sas"
        assertFalse(TravelParsing.isTravelText("Manchester United v Arsenal"))
        assertFalse(TravelParsing.isTravelText("Mississippi Delta blues night"))
        assertTrue(TravelParsing.isTravelText("Check in at Holiday Inn Express"))
        assertTrue(TravelParsing.isTravelText("B&B in the Lakes"))
        assertTrue(TravelParsing.isTravelText("United Airlines UA 901"))
        assertTrue(TravelParsing.isTravelText("Flight BA117"))
        assertTrue(TravelParsing.isTravelText("Delta Air Lines booking confirmation"))
        assertTrue(TravelParsing.isTravelText("Your e-ticket: MAN to HNL"))
    }

    @Test
    fun `airport codes count only in capitals as whole words`() {
        assertTrue(TravelParsing.isTravelText("LHR→JFK"))
        assertFalse(TravelParsing.isTravelText("lhr jfk"))
        assertFalse(TravelParsing.isTravelText("MADNESS tour"))
    }

    @Test
    fun `trip type ignores keywords inside other words`() {
        assertEquals(TripType.CITY, TravelDetection.inferTripType("Content review"))
        assertEquals(TripType.CITY, TravelDetection.inferTripType("Relationship retreat"))
        assertEquals(TripType.CITY, TravelDetection.inferTripType("Skin clinic"))
        assertEquals(TripType.SKI, TravelDetection.inferTripType("Ski week in Val Thorens"))
        assertEquals(TripType.CAMPING, TravelDetection.inferTripType("Tent pitch at Lakeside"))
        assertEquals(TripType.ROAD_TRIP, TravelDetection.inferTripType("Road-trip to Cornwall"))
        assertEquals(TripType.SKI, TravelDetection.inferTripType("Skiing in Val Thorens"))
    }

    @Test
    fun `trip types are raw values of the app enum`() {
        (
            TravelParsing.tripTypeKeywords.map { it.second } +
                TravelParsing.tripTypeRaw(
                    "",
                )
        ).forEach { assertNotNull(TripType.fromRaw(it), it) }
        assertEquals("family", TravelParsing.tripTypeRaw("Family flight to Orlando"))
        assertEquals("roadTrip", TravelParsing.tripTypeRaw("Road trip to Cornwall"))
        assertEquals("city", TravelParsing.tripTypeRaw("Flight to Paris"))
    }

    @Test
    fun `weather matches whole place names`() {
        assertEquals(WeatherCategory.MILD, TravelDetection.inferWeather("Romeo Street", 4))
        assertEquals(WeatherCategory.WARM, TravelDetection.inferWeather("Rome, Italy", 1))
        assertEquals(WeatherCategory.ARCTIC, TravelDetection.inferWeather("Tromsø", 7))
        assertEquals(WeatherCategory.TROPICAL, TravelDetection.inferWeather("Bali", 1))
    }

    @Test
    fun `weather is a raw value of the app enum`() {
        TravelParsing.destinationWeather.forEach { (place, raw) -> assertNotNull(WeatherCategory.fromRaw(raw), place) }
        assertEquals("arctic", TravelParsing.weatherRaw("Rovaniemi, Finland", 7))
        assertEquals("warm", TravelParsing.weatherRaw("Somewhere", 7))
        assertEquals("cold", TravelParsing.weatherRaw("Somewhere", 1))
        assertEquals("mild", TravelParsing.weatherRaw("Somewhere", 4))
        assertEquals("warm", TravelParsing.weatherRaw("Somewhere", 8))
        assertEquals("cold", TravelParsing.weatherRaw("Somewhere", 12))
    }

    @Test
    fun `destination follows the trip phrase even when lowercasing changes length`() {
        assertEquals("Lisbon", TravelDetection.extractDestination("Flight to Lisbon, 3 nights"))
        // "İ" lowercases to two code points; a match found in a lowercased copy would point past the text.
        assertEquals("X", TravelDetection.extractDestination("İİİİİİ FLIGHT TO X"))
    }

    @Test
    fun `destination is null when the text names none`() {
        assertEquals("Lisbon", TravelParsing.destination("Flight to Lisbon, 3 nights"))
        assertEquals("Rome", TravelParsing.destination("Hilton reservation in Rome"))
        assertEquals("London", TravelParsing.destination("Boarding pass BA117 LHR"))
        assertNull(TravelParsing.destination("Hotel booking confirmed"))
        assertEquals("Unknown Destination", TravelDetection.extractDestination("Hotel booking confirmed"))
        // The place after the phrase: its first line, before punctuation, at most three words.
        assertEquals("Santa Cruz de", TravelParsing.destination("Trip to Santa Cruz de Tenerife"))
        assertEquals("Cornwall", TravelParsing.destination("trip to Cornwall\nPack wellies"))
    }

    @Test
    fun `destination and weather use the earliest place in the text`() {
        repeat(5) {
            assertEquals("Paris", TravelParsing.destination("Paris then London then Rome"))
            assertEquals("Rome", TravelParsing.destination("Rome, with a day in Paris"))
            assertEquals("cold", TravelParsing.weatherRaw("New York and Miami", 4))
            assertEquals("tropical", TravelParsing.weatherRaw("Miami and New York", 4))
        }
        assertEquals("Paris", TravelParsing.destination("Hotel in Lisbon, flight to Paris, trip to Rome"))
        assertEquals("New York", TravelParsing.earliestPhrase(listOf("York", "New York"), TravelParsing.normalizedWords("New York")))
        assertNull(TravelParsing.earliestPhrase(listOf("Paris"), TravelParsing.normalizedWords("Parisian")))
        // Two places starting together: the longer one.
        assertEquals("New York", TravelParsing.earliestPhrase(listOf("New", "New York"), TravelParsing.normalizedWords("New York trip")))
    }

    @Test
    fun `shared text needs a strong sign or two weak ones`() {
        assertFalse(TravelParsing.isLikelyBooking("Holiday cookies: flour, sugar, butter"))
        assertFalse(TravelParsing.isLikelyBooking("Check out this Southwest chicken salad"))
        assertFalse(TravelParsing.isLikelyBooking("Cruise control cupcakes"))
        assertFalse(TravelParsing.isLikelyBooking("Headed to the shops: milk, eggs"))
        assertFalse(TravelParsing.isLikelyBooking("MIX the SAN Marzano tomatoes")) // one code-like word
        assertFalse(TravelParsing.isLikelyBooking(""))
        assertFalse(TravelParsing.isLikelyBooking("LHR LHR")) // the same code twice is one sign
        assertTrue(TravelParsing.isLikelyBooking("Trip to Rome in May"))
        assertTrue(TravelParsing.isLikelyBooking("Your easyJet booking"))
        assertTrue(TravelParsing.isLikelyBooking("Hilton reservation"))
        assertTrue(TravelParsing.isLikelyBooking("Flight BA117 LHR"))
        assertTrue(TravelParsing.isLikelyBooking("LHR→JFK"))
        assertTrue(TravelParsing.isLikelyBooking("Check-in from 3pm on arrival"))
        assertFalse(TravelParsing.isLikelyBooking("Check-in 3pm, check out the Southwest menu")) // everyday words only
        assertTrue(TravelParsing.isTravelText("Flight BA117"))
    }

    @Test
    fun `single-day all-day events without a location are not trips`() {
        val start = at(2026, 7, 15)
        val endOfDay = at(2026, 7, 15, 23, 59, 59)
        val threeDays = at(2026, 7, 18, 23, 59, 59)
        assertTrue(TravelDetection.isDayMarker(true, "", start, endOfDay, zone))
        assertTrue(TravelDetection.isDayMarker(true, "  ", start, endOfDay, zone))
        assertFalse(TravelDetection.isDayMarker(true, "Paris", start, endOfDay, zone))
        assertFalse(TravelDetection.isDayMarker(true, "", start, threeDays, zone))
        assertFalse(TravelDetection.isDayMarker(false, "", start, endOfDay, zone))
        // Into a second calendar day: a real (short) trip.
        assertFalse(TravelDetection.isDayMarker(true, "", start, at(2026, 7, 16, 12), zone))
    }

    @Test
    fun `calendar events become trips only when they are travel`() {
        val trip =
            assertNotNull(
                TravelDetection.trip(
                    "Flight to Rome",
                    "LHR Terminal 5",
                    "Beach day",
                    at(2026, 1, 10, 9),
                    at(2026, 1, 14, 18),
                    false,
                    "ev-1",
                    zone,
                ),
            )
        // As on iOS: title, location and notes are read as one line, so up to three words follow "flight to".
        assertEquals("Rome LHR Terminal", trip.destination)
        assertEquals(TripType.BEACH, trip.tripType)
        assertEquals(WeatherCategory.WARM, trip.weatherCategory)
        assertEquals(4, trip.durationDays(zone))
        assertEquals("ev-1", trip.calendarEventId)
        // No end: three days.
        assertEquals(3, TravelDetection.trip("Flight to Oslo", null, null, at(2026, 1, 10), null, false, "ev-2", zone)?.durationDays(zone))
        assertNull(TravelDetection.trip("Dentist", null, null, at(2026, 1, 10), null, false, "ev-3", zone))
        assertNull(TravelDetection.trip("Holiday", "", null, at(2026, 1, 10), at(2026, 1, 10, 23), true, "ev-4", zone))
    }

    @Test
    fun `only calendar trips never seen before are suggested, once per event`() {
        fun trip(id: String?) =
            DetectedTrip(destination = "Rome", startDate = at(2026, 1, 1), endDate = at(2026, 1, 3), calendarEventId = id)
        val trips = listOf(trip("a"), trip("b"), trip("b"), trip(null), trip("c"))
        assertEquals(listOf("b", "c"), TravelDetection.unseenTrips(trips, setOf("a")).map { it.calendarEventId })
    }

    @Test
    fun `free text from Siri resolves trip types leniently`() {
        assertEquals(
            TripType.ROAD_TRIP,
            DetectedTrip(destination = "x", startDate = at(2026, 1, 1), endDate = at(2026, 1, 1), tripTypeRaw = "Road trip").tripType,
        )
        assertEquals(
            TripType.GENERAL,
            DetectedTrip(destination = "x", startDate = at(2026, 1, 1), endDate = at(2026, 1, 1), tripTypeRaw = "Moon").tripType,
        )
        assertEquals(
            WeatherCategory.ARCTIC,
            DetectedTrip(
                destination = "x",
                startDate = at(2026, 1, 1),
                endDate = at(2026, 1, 1),
                weatherCategoryRaw = " ARCTIC!",
            ).weatherCategory,
        )
        assertEquals(1, DetectedTrip(destination = "x", startDate = at(2026, 1, 1, 9), endDate = at(2026, 1, 1, 17)).durationDays(zone))
    }

    // Packing lists

    private fun quantity(
        name: String,
        items: List<PackingListGenerator.PackItem>,
    ) = items.firstOrNull { it.name == name }?.quantity

    @Test
    fun `overlapping groups list each item once`() {
        val cruise = PackingListGenerator.items(7, WeatherCategory.WARM, TripType.CRUISE)
        assertEquals(1, cruise.count { it.name == "Swimsuit" })
        val ski = PackingListGenerator.items(4, WeatherCategory.ARCTIC, TripType.SKI)
        assertEquals(1, ski.count { it.name == "Hand Warmers" })
        assertEquals(1, ski.count { it.name == "Neck Gaiter" })
        assertEquals(ski.size, ski.map { it.name.lowercase() }.toSet().size)
    }

    @Test
    fun `dedupe keeps the first name with the largest quantity`() {
        val items =
            PackingListGenerator.deduplicated(
                listOf(
                    PackingListGenerator.PackItem("Socks", 2.0),
                    PackingListGenerator.PackItem("Hat"),
                    PackingListGenerator.PackItem("socks", 5.0),
                    PackingListGenerator.PackItem("SOCKS", 1.0),
                ),
            )
        assertEquals(listOf(PackingListGenerator.PackItem("Socks", 5.0), PackingListGenerator.PackItem("Hat")), items)
    }

    @Test
    fun `underwear and socks scale with trip length`() {
        val weekend = PackingListGenerator.items(2, WeatherCategory.MILD, TripType.CITY)
        assertEquals(3.0, quantity("Underwear", weekend))
        assertEquals(3.0, quantity("Socks", weekend))
        val fortnight = PackingListGenerator.items(14, WeatherCategory.MILD, TripType.CITY)
        assertEquals(10.0, quantity("Underwear", fortnight))
        assertEquals(1.0, quantity("Laundry Bag", fortnight))
    }

    @Test
    fun `days are clamped to one through sixty`() {
        val huge = PackingListGenerator.items(100_000, WeatherCategory.MILD, TripType.GENERAL)
        assertEquals(30.0, quantity("T-Shirts", huge))
        assertEquals(20.0, quantity("Pants", huge))
        val negative = PackingListGenerator.items(-3, WeatherCategory.MILD, TripType.GENERAL)
        assertEquals(2.0, quantity("T-Shirts", negative))
        assertEquals(2.0, quantity("Underwear", negative))
        assertNull(quantity("Laundry Bag", negative))
        // Laundry items from six days.
        assertNull(quantity("Laundry Bag", PackingListGenerator.items(5, WeatherCategory.MILD, TripType.GENERAL)))
        assertEquals(1.0, quantity("Laundry Bag", PackingListGenerator.items(6, WeatherCategory.MILD, TripType.GENERAL)))
    }

    @Test
    fun `business trips add a shirt a day up to five and the list starts with essentials`() {
        val items = PackingListGenerator.items(7, WeatherCategory.COLD, TripType.BUSINESS)
        assertEquals(5.0, quantity("Dress Shirts", items))
        assertEquals(listOf("Passport", "Phone Charger", "Wallet"), items.take(3).map { it.name })
        assertEquals(listOf("Laundry Bag", "Stain Remover", "Travel Detergent"), items.takeLast(3).map { it.name })
        assertNull(quantity("Dress Shirts", PackingListGenerator.items(7, WeatherCategory.COLD, TripType.CITY)))
    }

    @Test
    fun `generated list is a packing list named for the destination`() {
        val trip =
            DetectedTrip(
                destination = "Rome",
                startDate = at(2026, 7, 1),
                endDate = at(2026, 7, 4),
                tripTypeRaw = "beach",
                weatherCategoryRaw = "warm",
            )
        val (list, items) = PackingListGenerator.generate(trip, zone) { if (it == "Passport") "🛂" else null }
        assertEquals("Trip to Rome", list.name)
        assertEquals("🏖️", list.emoji)
        assertEquals(ListType.PACKING, list.listType)
        assertEquals("#007AFF", list.accentColorHex)
        assertEquals(PackingListGenerator.items(3, WeatherCategory.WARM, TripType.BEACH).map { it.name }, items.map { it.name })
        assertEquals(items.indices.toList(), items.map { it.sortOrder })
        assertEquals("🛂", items.first().emoji)
        assertEquals("", items[1].emoji)
        assertTrue(items.all { it.unit == "each" })
    }

    // Recipes

    @Test
    fun `JSON-LD recipe is found at top level, in arrays and in graphs`() {
        val recipe = """{"@type": "Recipe", "name": "Soup", "recipeIngredient": ["Leeks", "Stock"]}"""
        val graph = """{"@context": "https://schema.org", "@graph": [{"@type": "WebPage"}, $recipe]}"""
        val array = """[{"@type": "Organization"}, {"@graph": [$recipe]}]"""
        for (block in listOf(recipe, graph, array)) {
            val parsed = RecipeImport.parseRecipeFromJsonLd(block, "https://example.com")
            assertEquals("Soup", parsed?.name)
            assertEquals(listOf("Leeks", "Stock"), parsed?.ingredients)
        }
        assertNull(RecipeImport.parseRecipeFromJsonLd("""{"@type": "Recipe", "name": "Empty"}""", ""))
        assertNull(RecipeImport.parseRecipeFromJsonLd("not json", ""))
    }

    @Test
    fun `recipe fields read every shape sites use`() {
        val json =
            """
            {"@type": ["Recipe", "NewsArticle"], "name": "Pie", "recipeIngredient": ["Flour"],
             "image": [{"url": "https://img/1.jpg"}], "recipeYield": 4, "prepTime": "PT1H15M", "cookTime": "PT45M",
             "recipeInstructions": [{"@type": "HowToStep", "text": "Mix"}, {"name": "Bake"}, {"other": 1}]}
            """.trimIndent()
        val pie = assertNotNull(RecipeImport.parseRecipeFromJsonLd(json, "https://pies.example"))
        assertEquals("https://img/1.jpg", pie.imageUrl)
        assertEquals("4", pie.servings)
        assertEquals("1h 15m", pie.prepTime)
        assertEquals("45m", pie.cookTime)
        assertEquals(listOf("Mix", "Bake"), pie.instructions)
        assertEquals("https://pies.example", pie.sourceUrl)

        val strings =
            assertNotNull(
                RecipeImport.parseRecipeFromJsonLd(
                    """{"@type": "Recipe", "name": "Tea", "recipeIngredient": ["Tea"], "image": "a.jpg", "recipeYield": ["2 cups", "x"], "recipeInstructions": "Brew."}""",
                    "",
                ),
            )
        assertEquals(listOf("a.jpg", "2 cups"), listOf(strings.imageUrl, strings.servings))
        assertEquals(listOf("Brew."), strings.instructions)
        assertEquals(
            "b.jpg",
            RecipeImport
                .parseRecipeFromJsonLd(
                    """{"@type": "Recipe", "name": "x", "recipeIngredient": ["y"], "image": {"url": "b.jpg"}}""",
                    "",
                )?.imageUrl,
        )
        // Mixed ingredient lists aren't read, as on iOS.
        assertNull(RecipeImport.parseRecipeFromJsonLd("""{"@type": "Recipe", "name": "x", "recipeIngredient": ["y", 2]}""", ""))
        assertNull(RecipeImport.parseRecipeFromJsonLd("""{"@type": "Recipe", "name": 7, "recipeIngredient": ["y"]}""", ""))
    }

    @Test
    fun `durations not in hours and minutes pass through or vanish`() {
        assertEquals("2h", RecipeImport.formatIsoDuration("PT2H"))
        assertNull(RecipeImport.formatIsoDuration("PT0M"))
        assertEquals("P1DT2H", RecipeImport.formatIsoDuration("P1DT2H"))
        assertNull(RecipeImport.formatIsoDuration(null))
    }

    /**
     * iOS reads the parts with ICU's `\d` and then Swift's `Int`, which takes ASCII digits only: "٢" is found but
     * isn't a number. Android's regex is ICU too, and Kotlin's `toInt` would read "٢" as 2, so the JDK (ASCII `\d`)
     * and ART gave different answers before (`:compat:device` runs this on ART).
     */
    @Test
    fun `duration parts in other digits are found but not read, as on iOS`() {
        assertNull(RecipeImport.formatIsoDuration("PT٢H"))
        assertEquals("15m", RecipeImport.formatIsoDuration("PT١H15M"))
        assertEquals("1h 30m", RecipeImport.formatIsoDuration("PT1H30M"))
    }

    @Test
    fun `json-ld blocks are found in a page`() {
        val html =
            """
            <html><head>
            <script type="application/ld+json">{"@type": "WebSite"}</script>
            <SCRIPT TYPE='application/ld+json' data-x="1">
              {"@type": "Recipe", "name": "Soup", "recipeIngredient": ["Leeks"]}
            </SCRIPT>
            <script type="application/ld+json">   </script>
            <script>var x = 1</script>
            </head></html>
            """.trimIndent()
        assertEquals(2, RecipeImport.extractJsonLd(html).size)
        assertEquals("Soup", RecipeImport.parsePage(html, "https://x")?.name)
        assertNull(RecipeImport.parsePage("<html></html>", "https://x"))
        // ICU's `\s`, as on iOS and Android, takes a no-break space around the `=` too.
        assertEquals(listOf("{}"), RecipeImport.extractJsonLd("<script type\u00A0=\u00A0\"application/ld+json\">{}</script>"))
    }

    @Test
    fun `only public https hosts may be fetched`() {
        listOf(
            "localhost",
            "printer.local",
            "db.internal",
            "10.0.0.1",
            "127.0.0.1",
            "0.0.0.0",
            "169.254.169.254",
            "192.168.1.1",
            "172.16.0.1",
            "172.31.255.255",
            "::1",
            "fe80::1",
            "fd00::1",
            "",
        ).forEach { assertFalse(RecipeImport.isPublicHost(it), it) }
        listOf("bbcgoodfood.com", "172.32.0.1", "172.15.0.1", "8.8.8.8", "2001:4860::8888", "999.1.1.1").forEach {
            assertTrue(RecipeImport.isPublicHost(it), it)
        }
        assertTrue(RecipeImport.isFetchable("https://www.bbcgoodfood.com/recipes/soup"))
        assertFalse(RecipeImport.isFetchable("http://www.bbcgoodfood.com/recipes/soup"))
        assertFalse(RecipeImport.isFetchable("https://169.254.169.254/latest"))
        assertFalse(RecipeImport.isFetchable("not a url"))
    }
}

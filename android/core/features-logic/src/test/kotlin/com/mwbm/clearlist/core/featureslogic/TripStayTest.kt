package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.Place
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TripStayTests (ClearlistTests/BookingImportTests.swift, same names): Add Stay's check-in and check-out
 * (F5 §3, docs/plans/designs/F5-trip-setup.md) and the leg a stay goes in (F6 §1, docs/plans/designs/F6-stay-finds-its-leg.md).
 */
class TripStayTest {
    private val johannesburg = ZoneId.of("Africa/Johannesburg")
    private val hotel =
        Place(
            name = "Hotel A",
            address = "Sandton, Johannesburg",
            latitude = -26.107,
            longitude = 28.057,
            appleMapsId = null,
            timeZoneId = "Africa/Johannesburg",
        )
    private val week =
        listOf("2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05", "2027-03-06", "2027-03-07", "2027-03-08")

    @Test
    fun aStayIsACheckInAndACheckOutAsImportNamesThem() {
        val drafts = TripStay.drafts(" Hotel A ", hotel, "2027-03-01", "2027-03-04", johannesburg, "jnb")
        assertEquals(listOf("Check in: Hotel A", "Check out: Hotel A"), drafts.map { it.name })
        assertEquals(listOf(BookingRole.CHECK_IN, BookingRole.CHECK_OUT), drafts.map { it.role })
        assertTrue(drafts.all { it.kind == BookingKind.HOTEL && it.place == hotel && it.end == null && it.included })
        assertEquals(listOf("2027-03-01", "2027-03-04"), drafts.map { it.dayDate })
        // 15:00 and 11:00 in Johannesburg (UTC+2).
        assertEquals(listOf(1_803_906_000L, 1_804_150_800L), drafts.map { it.start })
        assertEquals(listOf(900, 660), drafts.map { it.minute })
        assertTrue(TripStay.drafts("  ", hotel, "2027-03-01", "2027-03-04", johannesburg, "jnb").isEmpty())
        assertEquals("Check in: Hotel A", TripStay.checkInName("Hotel A"))
        assertEquals("Check out: Hotel A", TripStay.checkOutName("Hotel A"))
    }

    @Test
    fun aStayIsProposedFromTheLastCheckOut() {
        assertEquals(DateRangePick("2027-03-01", "2027-03-08", proposed = true), TripStay.proposal(week, emptyList()))
        val plans =
            listOf(
                "Check in: Hotel A" to "2027-03-01",
                "Check out: Hotel A" to "2027-03-04",
                "Check out: Elsewhere" to "2027-03-20",
                "Check out: Untimed" to null,
                "Dinner" to "2027-03-06",
            )
        assertEquals(DateRangePick("2027-03-04", "2027-03-08", proposed = true), TripStay.proposal(week, plans))
        // A stay that checks out on the stop's last day leaves only that day: a tap on a later one is needed.
        assertEquals(
            DateRangePick("2027-03-08", null, proposed = true),
            TripStay.proposal(week, listOf("Check out: Hotel B" to "2027-03-08")),
        )
        assertNull(TripStay.proposal(emptyList(), emptyList()))
    }

    @Test
    fun aStayNeedsANightInsideTheStop() {
        assertTrue(TripStay.canAdd(DateRangePick("2027-03-01", "2027-03-04"), week))
        assertTrue(TripStay.canAdd(DateRangePick("2027-03-04", "2027-03-08", proposed = true), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-04", "2027-03-04"), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-04", null), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-07", "2027-03-10"), week))
        assertFalse(TripStay.isInside(DateRangePick("2027-03-07", "2027-03-10"), week))
        assertTrue(TripStay.isInside(DateRangePick("2027-03-04", null), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-01", "2027-03-04"), emptyList()))
    }

    // F6 §1: the leg a stay goes in (docs/plans/designs/F6-stay-finds-its-leg.md)

    private val jnbPoint = TravelPoint(-26.2041, 28.0473)
    private val cptPoint = TravelPoint(-33.9249, 18.4241)

    private fun days(
        first: Int,
        last: Int,
    ): List<String> = (first..last).map { "2027-03-" + it.toString().padStart(2, '0') }

    private fun leg(
        id: String,
        name: String,
        point: TravelPoint?,
        first: Int,
        last: Int,
        plans: List<Pair<String, String?>> = emptyList(),
    ): TripStay.Leg = TripStay.Leg(id, name, point, days(first, last), plans)

    private fun place(
        name: String,
        address: String,
        lat: Double,
        lng: Double,
    ): Place = Place(name = name, address = address, latitude = lat, longitude = lng)

    @Test
    fun aStayGoesToTheLegNearestTheHotel() {
        val legs = listOf(leg("jnb", "Johannesburg", jnbPoint, 1, 8), leg("cpt", "Cape Town", cptPoint, 8, 15))
        val tableBay = place("The Table Bay Hotel", "Quay 6, V&A Waterfront, Cape Town", -33.9022, 18.4210)
        assertEquals(TripStay.Match("cpt", byPlace = true, far = false), TripStay.leg(tableBay, legs, "jnb"))
        // Stellenbosch, 40 km from Cape Town: a day trip's distance.
        val winelands = place("Lanzerac", "Lanzerac Rd, Stellenbosch", -33.9321, 18.8602)
        assertEquals(TripStay.Match("cpt", byPlace = true, far = false), TripStay.leg(winelands, legs, null))
        val sandton = place("Hotel A", "Sandton, Johannesburg", -26.1076, 28.0567)
        assertEquals(TripStay.Match("jnb", byPlace = true, far = false), TripStay.leg(sandton, legs, "cpt"))
        // Before a hotel is picked: the leg the sheet is on.
        assertEquals(TripStay.Match("cpt", byPlace = false, far = false), TripStay.leg(null, legs, "cpt"))
        assertNull(TripStay.leg(sandton, emptyList(), null))
    }

    @Test
    fun aStayInATownVisitedTwiceGoesToTheVisitWithNightsLeft() {
        val sandton = place("Hotel A", "Sandton, Johannesburg", -26.1076, 28.0567)
        // The first visit is covered: its stay checks out on its last day.
        val legs =
            listOf(
                leg(
                    "jnb1",
                    "Johannesburg",
                    jnbPoint,
                    1,
                    4,
                    plans = listOf("Check in: Hotel A" to "2027-03-01", "Check out: Hotel A" to "2027-03-04"),
                ),
                leg("cpt", "Cape Town", cptPoint, 4, 12),
                leg("jnb2", "Johannesburg", jnbPoint, 12, 15),
            )
        assertEquals("jnb2", TripStay.leg(sandton, legs, null)?.leg)
        assertEquals("jnb2", TripStay.leg(sandton, legs, "cpt")?.leg)
        // The visit the sheet is on wins over the other.
        assertEquals("jnb1", TripStay.leg(sandton, legs, "jnb1")?.leg)
        // With nights left on both, the first.
        val open = listOf(leg("jnb1", "Johannesburg", jnbPoint, 1, 4), legs[1], legs[2])
        assertEquals("jnb1", TripStay.leg(sandton, open, null)?.leg)
        // Before a hotel is picked, from the trip: the first leg with nights left.
        assertEquals("cpt", TripStay.leg(null, legs, null)?.leg)
    }

    @Test
    fun aStayMatchesALegWithoutAPlaceByName() {
        val legs = listOf(leg("cpt", "Cape Town", null, 1, 8), leg("bath", "Bath", null, 8, 10), leg("sao", "São Paulo", null, 10, 15))
        val silo = place("The Silo Hotel", "Silo Square, V&A Waterfront, Cape Town, 8001, South Africa", -33.9081, 18.4223)
        assertEquals(TripStay.Match("cpt", byPlace = true, far = false), TripStay.leg(silo, legs, "bath"))
        // Case and accents ignored.
        val unique = place("Hotel Unique", "Av. Brigadeiro Luis Antonio, 4700, SAO PAULO", -23.5822, -46.6656)
        assertEquals("sao", TripStay.leg(unique, legs, null)?.leg)
        // Whole words only: "Bathurst" isn't Bath. Nothing matches, and with no places "far" isn't known.
        val sydney = place("Hotel B", "Bathurst St, Sydney", -33.8757, 151.2067)
        assertEquals(TripStay.Match("sao", byPlace = false, far = false), TripStay.leg(sydney, legs, "sao"))
        assertTrue(TripStay.containsWords("cape town, 8001", "cape town"))
        assertFalse(TripStay.containsWords("bathurst st", "bath"))
        assertFalse(TripStay.containsWords("x", "bath"))
    }

    @Test
    fun aStayLegIsASuggestionUntilTheUserConfirmsIt() {
        val jnb = leg("jnb", "Johannesburg", jnbPoint, 1, 8)
        val cpt = leg("cpt", "Cape Town", cptPoint, 8, 15)
        val tableBay = place("The Table Bay Hotel", "Quay 6, V&A Waterfront, Cape Town", -33.9022, 18.4210)
        // Opened on Johannesburg's card: the user chose it.
        val fromJnb = TripStay.Pick.opening("jnb", listOf(jnb))
        assertEquals(TripStay.Pick("jnb", "jnb"), fromJnb)
        assertFalse(fromJnb.isSuggestion)
        // A Cape Town hotel suggests Cape Town; it isn't chosen until tapped.
        val suggested = fromJnb.hotel(TripStay.leg(tableBay, listOf(jnb, cpt), "jnb"))
        assertEquals(TripStay.Pick("cpt", "jnb", byHotel = true), suggested)
        assertTrue(suggested.isSuggestion)
        assertEquals(TripStay.Pick("cpt", "cpt", byHotel = true), suggested.confirmed())
        assertFalse(suggested.confirmed().isSuggestion)
        // Or another leg from the menu, chosen at once.
        assertEquals(TripStay.Pick("jnb", "jnb"), suggested.choosing("jnb"))
        // The hotel replaced by a far one, or removed: its suggestion goes, back to the user's choice.
        val kruger = place("Skukuza Rest Camp", "Kruger National Park, South Africa", -24.9948, 31.5969)
        assertEquals(fromJnb, suggested.hotel(TripStay.leg(kruger, listOf(jnb, cpt), "jnb")))
        assertEquals(fromJnb, suggested.hotel(TripStay.leg(null, listOf(jnb, cpt), "jnb")))
        // A hotel where the user already is changes nothing.
        val sandton = place("Hotel A", "Sandton, Johannesburg", -26.1076, 28.0567)
        val agreed = fromJnb.hotel(TripStay.leg(sandton, listOf(jnb, cpt), "jnb"))
        assertEquals(TripStay.Pick("jnb", "jnb", byHotel = true), agreed)
        assertFalse(agreed.isSuggestion)
        // From the trip: its first leg with nights left is only a suggestion, and a far hotel leaves it so.
        val fromTrip = TripStay.Pick.opening("trip", listOf(jnb, cpt))
        assertEquals(TripStay.Pick("jnb", null), fromTrip)
        assertTrue(fromTrip.isSuggestion)
        val far = fromTrip.hotel(TripStay.leg(kruger, listOf(jnb, cpt), "jnb"))
        assertEquals(TripStay.Pick("jnb", null), far)
        assertTrue(far.isSuggestion)
        // A trip with one leg has nothing to choose between; none, nothing to suggest.
        assertFalse(TripStay.Pick.opening("trip", listOf(cpt)).isSuggestion)
        assertEquals(TripStay.Pick(null, null), TripStay.Pick.opening("trip", emptyList()))
        assertFalse(TripStay.Pick.opening("trip", emptyList()).isSuggestion)
    }

    /** F7 §4: after a stay is added, Add Next Stay suggests the first leg with nights left, counting the new check-out. */
    @Test
    fun aStayAddedSuggestsTheNextLegWithNightsLeft() {
        val legs = listOf(leg("jnb", "Johannesburg", jnbPoint, 1, 8), leg("cpt", "Cape Town", cptPoint, 8, 15))
        assertEquals("cpt", TripStay.nextLeg("Saxon", "jnb", "2027-03-08", legs)?.id)
        // Checking out before the leg's last day leaves nights there: the next stay is in the same leg.
        assertEquals("jnb", TripStay.nextLeg("Saxon", "jnb", "2027-03-05", legs)?.id)
        // Every night booked: nothing to suggest.
        val booked =
            listOf(
                leg("jnb", "Johannesburg", jnbPoint, 1, 8),
                leg("cpt", "Cape Town", cptPoint, 8, 15, plans = listOf("Check out: Table Bay" to "2027-03-15")),
            )
        assertNull(TripStay.nextLeg("Saxon", "jnb", "2027-03-08", booked))
        // A check-in alone books nothing.
        val checkIn = listOf(leg("jnb", "Johannesburg", jnbPoint, 1, 8, plans = listOf("Check in: Saxon" to "2027-03-01")))
        assertEquals("jnb", TripStay.nextLeg("Other", "cpt", "2027-03-15", checkIn)?.id)
    }

    /** F7 §2: the suggestion says why: how far the hotel is from the leg's place, in whole kilometres or miles. */
    @Test
    fun aStaySaysHowFarTheHotelIsFromItsLeg() {
        val cpt = leg("cpt", "Cape Town", cptPoint, 8, 15)
        val tableBay = place("The Table Bay Hotel", "Quay 6, V&A Waterfront, Cape Town", -33.9022, 18.4210)
        val meters = TripStay.meters(tableBay, cpt) ?: 0.0
        assertTrue(meters > 2_500 && meters < 2_600)
        assertEquals("3 km", TripStay.distanceText(meters, miles = false))
        assertEquals("2 mi", TripStay.distanceText(meters, miles = true))
        assertNull(TripStay.meters(tableBay, leg("cpt", "Cape Town", null, 8, 15)))
        assertEquals("1 km", TripStay.distanceText(120.0, miles = false))
        assertEquals("1 mi", TripStay.distanceText(120.0, miles = true))
        assertEquals("45 km", TripStay.distanceText(45_400.0, miles = false))
        assertEquals("46 km", TripStay.distanceText(45_500.0, miles = false))
        assertTrue(TripStay.usesMiles("GB") && TripStay.usesMiles("us"))
        assertFalse(TripStay.usesMiles("ZA") || TripStay.usesMiles(null))
    }

    @Test
    fun aStayFarFromEveryLegStaysWhereItIsAndSaysSo() {
        val legs = listOf(leg("jnb", "Johannesburg", jnbPoint, 1, 8), leg("cpt", "Cape Town", cptPoint, 8, 15))
        // Skukuza, in the Kruger, is 380 km from Johannesburg.
        val kruger = place("Skukuza Rest Camp", "Kruger National Park, South Africa", -24.9948, 31.5969)
        assertEquals(TripStay.Match("cpt", byPlace = false, far = true), TripStay.leg(kruger, legs, "cpt"))
        assertEquals(TripStay.Match("jnb", byPlace = false, far = true), TripStay.leg(kruger, legs, null))
        // A leg with a place never matches by name: "Paris" in Las Vegas is far from Paris.
        val paris = listOf(leg("par", "Paris", TravelPoint(48.8566, 2.3522), 1, 4))
        val vegas = place("Paris Las Vegas", "3655 Las Vegas Blvd S, Las Vegas", 36.1125, -115.1707)
        assertEquals(TripStay.Match("par", byPlace = false, far = true), TripStay.leg(vegas, paris, "par"))
        // With a leg without a place, "far" isn't known.
        val mixed = listOf(legs[0], leg("cpt", "Cape Town", null, 8, 15))
        assertEquals(TripStay.Match("jnb", byPlace = false, far = false), TripStay.leg(kruger, mixed, "jnb"))
    }

    // F8 §1: the user's stays teach a leg where it is (docs/plans/designs/F8-suggestions-you-can-trust.md)

    @Test
    fun aHotelNearAnEarlierStaySuggestsThatStaysLeg() {
        val pta = TravelPoint(-25.7479, 28.2293)
        // The InterContinental at the airport: 20 km from Johannesburg, 43 km from Pretoria.
        val airport = place("InterContinental O.R. Tambo", "O.R. Tambo International Airport, Kempton Park", -26.1325, 28.2321)
        val airportPoint = TravelPoint(airport.latitude, airport.longitude)
        val protea = place("Protea O.R. Tambo", "Kempton Park", -26.1360, 28.2290)
        val checkIn = TripStay.checkInName(protea.name)
        val stays = TripStay.stays(listOf(checkIn to protea, TripStay.checkOutName(protea.name) to protea))
        assertEquals(listOf(TripStay.Stay("Protea O.R. Tambo", TravelPoint(-26.1360, 28.2290))), stays)
        val jnb = leg("jnb", "Johannesburg", jnbPoint, 1, 4)

        fun pretoria(checkOut: Int): TripStay.Leg =
            leg(
                "pta",
                "Pretoria",
                pta,
                4,
                8,
                plans = listOf(checkIn to days(4, 4)[0], TripStay.checkOutName(protea.name) to days(checkOut, checkOut)[0]),
            ).copy(stays = stays)
        // Before any stay, the nearest place wins: Johannesburg.
        assertEquals(
            TripStay.Match("jnb", byPlace = true, far = false),
            TripStay.leg(airport, listOf(jnb, leg("pta", "Pretoria", pta, 4, 8)), null),
        )
        // The user put the Protea, 500 m away, in Pretoria, which still has nights: the airport hotel goes there too.
        val learned = listOf(jnb, pretoria(checkOut = 5))
        assertEquals(TripStay.Match("pta", byPlace = true, far = false), TripStay.leg(airport, learned, null))
        val near = TripStay.near(airportPoint, learned[1])
        assertEquals("Protea O.R. Tambo", near?.stay)
        assertTrue((near?.meters ?: 0.0) > 450 && (near?.meters ?: 0.0) < 550)
        assertNull(TripStay.near(airportPoint, jnb)?.stay)
        // A leg whose nights are all booked doesn't pull: its own place counts, as before.
        val full = listOf(jnb, pretoria(checkOut = 8))
        assertEquals(TripStay.Match("jnb", byPlace = true, far = false), TripStay.leg(airport, full, null))
        assertNull(TripStay.near(airportPoint, full[1])?.stay)
    }

    @Test
    fun aLegWithoutAPlaceLearnsItFromItsStays() {
        // Skukuza is the user's first stay in "Safari", a leg without a place; Lower Sabie is 35 km from it.
        val skukuza = place("Skukuza Rest Camp", "Skukuza, Mpumalanga", -24.9948, 31.5969)
        val lowerSabie = place("Lower Sabie Rest Camp", "Lower Sabie, Mpumalanga", -25.1197, 31.9168)
        val safari =
            leg(
                "saf",
                "Safari",
                null,
                4,
                8,
                plans = listOf(TripStay.checkInName(skukuza.name) to days(4, 4)[0], TripStay.checkOutName(skukuza.name) to days(6, 6)[0]),
            )
        val jnb = leg("jnb", "Johannesburg", jnbPoint, 1, 4)
        assertEquals(TripStay.Match("jnb", byPlace = false, far = false), TripStay.leg(lowerSabie, listOf(jnb, safari), "jnb"))
        val learned = safari.copy(stays = TripStay.stays(listOf(TripStay.checkInName(skukuza.name) to skukuza)))
        assertEquals(TripStay.Match("saf", byPlace = true, far = false), TripStay.leg(lowerSabie, listOf(jnb, learned), "jnb"))
        // Every leg now says where it is, so a hotel near none of them is far.
        val vegas = place("Paris Las Vegas", "3655 Las Vegas Blvd S, Las Vegas", 36.1125, -115.1707)
        assertEquals(TripStay.Match("jnb", byPlace = false, far = true), TripStay.leg(vegas, listOf(jnb, learned), "jnb"))
        // Only check-ins with a place and a hotel's name are stays.
        assertTrue(TripStay.stays(listOf("Check in: " to skukuza, "Check in: Somewhere" to null, "Dinner" to skukuza)).isEmpty())
    }

    // F8 §2: an import points out a hotel near another stop than its dates

    @Test
    fun anImportedHotelNearAnotherStopIsPointedOutAndMovesInOneTap() {
        val zone = ZoneId.of("Africa/Johannesburg")
        val nodes =
            listOf(
                BookingNode("root", name = "South Africa", zoneId = "Africa/Johannesburg", firstDay = "2027-03-01", lastDay = "2027-03-15"),
                BookingNode("jnb", "root", "Johannesburg", null, "2027-03-01", "2027-03-08", jnbPoint.lat, jnbPoint.lng, 0),
                BookingNode("cpt", "root", "Cape Town", null, "2027-03-08", "2027-03-15", cptPoint.lat, cptPoint.lng, 1),
            )

        fun hotel(
            name: String,
            city: String,
            from: String,
            to: String,
        ): BookingEntry {
            val at = BookingPlace(name = name, city = city, country = "South Africa", timeZone = "Africa/Johannesburg")
            return BookingEntry(
                kind = BookingKind.HOTEL,
                title = name,
                start = BookingEndpoint(from, "15:00", at),
                end = BookingEndpoint(to, "11:00", at),
            )
        }
        // The Table Bay, in Cape Town, booked on Johannesburg's days (the dates or the stops are wrong); the Saxon, in
        // Johannesburg, on its own; dinner in Cape Town on a Johannesburg day is a day out, not a hotel.
        val tableBay = hotel("The Table Bay Hotel", "Cape Town", "2027-03-03", "2027-03-06")
        val saxon = hotel("The Saxon", "Johannesburg", "2027-03-01", "2027-03-03")
        val dinnerAt = BookingPlace(name = "La Colombe", city = "Cape Town", country = "South Africa", timeZone = "Africa/Johannesburg")
        val dinner =
            BookingEntry(kind = BookingKind.RESTAURANT, title = "La Colombe", start = BookingEndpoint("2027-03-04", "19:00", dinnerAt))
        val points =
            listOf(
                tableBay to TravelPoint(-33.9022, 18.4210),
                saxon to TravelPoint(-26.1186, 28.0336),
                dinner to TravelPoint(-34.0263, 18.4189),
            )
        val resolved =
            points
                .associate { (entry, point) ->
                    val query = BookingText.placeQuery(entry.start?.place, entry.kind) ?: error("no query")
                    query to Place(name = entry.title, latitude = point.lat, longitude = point.lng, timeZoneId = "Africa/Johannesburg")
                }
        val context = BookingContext("2027-02-01", zone, canEdit = true, canShape = false, nodes = nodes, resolved = resolved)
        var review = BookingReview(listOf(tableBay, saxon, dinner), context)
        val table = review.drafts.filter { it.name.endsWith("The Table Bay Hotel") }
        assertTrue(table.size == 2 && table.all { it.target == BookingTarget.Node("jnb") }, "its dates are Johannesburg's")
        assertTrue(table.all { review.nearStop(it)?.name == "Cape Town" })
        assertTrue(review.drafts.filter { it.name.endsWith("The Saxon") }.all { review.nearStop(it) == null })
        assertTrue(review.drafts.filter { it.kind == BookingKind.RESTAURANT }.all { it.flags.nearStop == null }, "only hotels")
        // One tap moves the check-in and the check-out; the rows then are the person's, so nothing is pointed out.
        review = review.moveToNearStop(table[0].key)
        val moved = review.drafts.filter { it.name.endsWith("The Table Bay Hotel") }
        assertTrue(moved.all { it.target == BookingTarget.Node("cpt") && review.nearStop(it) == null })
        // A row the person moved somewhere else isn't pointed out either.
        var other = BookingReview(listOf(tableBay), context)
        val checkIn = other.drafts.first { it.role == BookingRole.CHECK_IN }
        other = other.retarget(checkIn.key, BookingTarget.NotInStop)
        assertNull(other.nearStop(other.drafts.first { it.role == BookingRole.CHECK_IN }))
        assertEquals("Cape Town", other.nearStop(other.drafts.first { it.role == BookingRole.CHECK_OUT })?.name)
    }
}

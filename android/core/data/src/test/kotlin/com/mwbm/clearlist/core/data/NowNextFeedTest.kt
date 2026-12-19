package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Collecting the plans of the live trips (holiday plan M9a §2.2; iOS `NowNextCollectorTests` and `NowNextServiceTests`, over the same
 * fixture: a root with one London stop of two days). [NowNextFeed.collect] is the pure part; the Room query is `NowNextFeedRoomTest`.
 */
class NowNextFeedTest {
    private val london = ZoneId.of("Europe/London")
    private val paris = ZoneId.of("Europe/Paris")
    private val day1 = "2026-06-02"
    private val day2 = "2026-06-03"
    private val created = Instant.parse("2026-05-01T10:00:00Z")

    private fun place(
        name: String,
        lat: Double,
        lng: Double,
        zone: String = "Europe/London",
    ) = Place(name, null, lat, lng, null, zone)

    private val root =
        ClearList(
            name = "Spring tour",
            emoji = "🧭",
            accentColorHex = "#2DD4BF",
            layout = TripLayout.ITINERARY,
            eventDate = TripTime.noon(day1, london),
            eventEndDate = TripTime.noon(day2, london),
            createdAt = created,
            updatedAt = created,
        )
    private val stop =
        ClearList(
            name = "London",
            layout = TripLayout.ITINERARY,
            parentListId = root.id,
            rootListId = root.id,
            eventDate = TripTime.noon(day1, london),
            eventEndDate = TripTime.noon(day2, london),
            place = place("London", 51.5074, -0.1278),
            isArchived = true,
            archiveReason = TripLayout.FILED_REASON,
            createdAt = created,
            updatedAt = created,
        )

    private fun item(
        name: String,
        minute: Int?,
        day: String? = day1,
        order: Int = 0,
        at: Place? = null,
        zone: ZoneId = london,
        duration: Int? = 60,
    ) = ListItem(
        name = name,
        category = AisleCategory.OTHER,
        sortOrder = order,
        dayDate = day,
        startAt = minute?.let { TripTime.instant(day ?: day1, it, zone) },
        durationMinutes = duration,
        place = at,
        createdAt = created,
    )

    private fun rows(
        items: List<ListItem>,
        vararg lists: ClearList = arrayOf(root, stop),
    ) = listOf(TripTreeRows(lists.toList(), mapOf(root.id to emptyList(), stop.id to items)))

    private fun collect(
        rows: List<TripTreeRows>,
        values: (TravelRequest) -> TravelValue? = { null },
        me: String? = null,
    ) = NowNextFeed.collect(rows, TravelMode.WALK, me, london, values)

    @Test
    fun `timed plans become values with lowercase ids and the stops zone`() {
        val museum = item("Museum", 600)
        val data = collect(rows(listOf(museum, item("Lunch", 780, order = 1))))
        val plan = data.plans.first { it.name == "Museum" }
        assertEquals(museum.id.toString().lowercase(), plan.id)
        assertEquals(root.id.toString().lowercase(), plan.tripId)
        assertEquals(stop.id.toString().lowercase(), plan.stopId)
        assertEquals(listOf(day1, "Europe/London"), listOf(plan.day, plan.zoneId))
        assertEquals(TripTime.instant(day1, 600, london)!!.epochSecond, plan.start)
        assertEquals(listOf("Spring tour"), data.trips.values.map { it.name })
        assertEquals(london, data.zones.getValue(stop.id.toString().lowercase()))
    }

    @Test
    fun `ideas never appear even with a remembered time`() {
        val idea = item("Idea", 600, day = null)
        val oldDay = item("Gone", 600, day = "2026-06-30")
        val data = collect(rows(listOf(idea, oldDay, item("Real", 660))))
        assertEquals(listOf("Real"), data.plans.map { it.name })
    }

    @Test
    fun `done and crossed out plans are carried for the rules to skip`() {
        val done = item("Done", 600).copy(isChecked = true)
        val crossed = item("Crossed", 660, order = 1).copy(crossedOutAt = created)
        val data = collect(rows(listOf(done, crossed)))
        assertEquals(listOf(true to false, false to true), data.plans.map { it.checked to it.crossedOut })
    }

    @Test
    fun `archived trips and templates are left out`() {
        val archived = root.copy(id = UUID.randomUUID(), isArchived = true)
        val template = root.copy(id = UUID.randomUUID(), isTemplate = true)
        val data = collect(listOf(TripTreeRows(listOf(archived), emptyMap()), TripTreeRows(listOf(template), emptyMap())))
        assertTrue(data.plans.isEmpty() && data.trips.isEmpty())
        // The live one is read.
        assertEquals(1, collect(rows(listOf(item("A", 600)))).trips.size)
    }

    @Test
    fun `a leg is found for the second plan and valued from the cache`() {
        val a = item("Museum", 600, at = place("Museum", 51.5194, -0.127))
        val b = item("Lunch", 780, order = 1, at = place("Dishoom", 51.5128, -0.1269))
        val asked = mutableListOf<TravelRequest>()
        val data =
            collect(rows(listOf(a, b)), { request ->
                asked += request
                TravelValue(840, false)
            })
        val first = data.plans.first { it.name == "Museum" }
        val second = data.plans.first { it.name == "Lunch" }
        assertNull(first.travelSeconds, "Nothing leads into the first plan")
        assertEquals(840L, second.travelSeconds)
        assertEquals(TravelMode.WALK, second.travelMode)
        val leg = data.legs.getValue(second.id)
        assertEquals("now-next|${a.id.toString().lowercase()}|${second.id}", leg.slot)
        assertEquals(asked.single(), leg.request)
    }

    @Test
    fun `a plan with a place says so, so Directions has somewhere to go`() {
        val data = collect(rows(listOf(item("Museum", 600, at = place("Museum", 51.5194, -0.127)), item("Walk", 780, order = 1))))
        assertTrue(data.plans.first { it.name == "Museum" }.hasCoordinates)
        assertFalse(data.plans.first { it.name == "Walk" }.hasCoordinates)
    }

    @Test
    fun `a stale value is used and the leg uses the earlier plans own mode`() {
        val a = item("Museum", 600, at = place("Museum", 51.5194, -0.127)).copy(travelModeToNext = TravelMode.DRIVE.raw)
        val b = item("Lunch", 780, order = 1, at = place("Dishoom", 51.5128, -0.1269))
        val data = collect(rows(listOf(a, b)), { TravelValue(600, true) })
        val plan = data.plans.first { it.name == "Lunch" }
        assertEquals(600L to TravelMode.DRIVE, plan.travelSeconds to plan.travelMode)
        assertEquals(
            TravelMode.DRIVE,
            data.legs
                .getValue(plan.id)
                .request.mode,
        )
    }

    @Test
    fun `travel leg is the previous place in day order`() {
        // Order is the day's: by time, not by the order the rows came in.
        val late = item("Dinner", 1080, order = 0, at = place("Padella", 51.5055, -0.091))
        val early = item("Museum", 600, order = 1, at = place("Museum", 51.5194, -0.127))
        val data = collect(rows(listOf(late, early)))
        val dinner = data.plans.first { it.name == "Dinner" }
        assertEquals("now-next|${early.id.toString().lowercase()}|${dinner.id}", data.legs.getValue(dinner.id).slot)
        assertEquals(setOf(dinner.id), data.legs.keys)
        // A plan without a place between them breaks the pair, as it does on the Day screen.
        val between = item("Coffee", 700, order = 2)
        assertTrue(collect(rows(listOf(late, early, between))).legs.isEmpty())
    }

    @Test
    fun `a crossed out plan is passed for the leg`() {
        val a = item("Museum", 600, at = place("Museum", 51.5194, -0.127))
        val picnic = item("Picnic", 700, order = 1, at = place("Hyde Park", 51.5073, -0.1657)).copy(crossedOutAt = created)
        val b = item("Lunch", 780, order = 2, at = place("Dishoom", 51.5128, -0.1269))
        val data = collect(rows(listOf(a, picnic, b)))
        val lunch = data.plans.first { it.name == "Lunch" }
        assertEquals("now-next|${a.id.toString().lowercase()}|${lunch.id}", data.legs.getValue(lunch.id).slot)
    }

    @Test
    fun `a shared trip reminds only the assignee of an assigned plan`() {
        val shared = root.copy(isSharedRemotely = true, sharedAccountScope = "acct")
        val mine = item("Mine", 600).copy(assignedTo = "Me", assignedToUserId = "AAAA")
        val theirs = item("Theirs", 660, order = 1).copy(assignedTo = "Sam", assignedToUserId = "bbbb")
        val nobody = item("Anyone", 720, order = 2)
        val data = collect(rows(listOf(mine, theirs, nobody), shared, stop), me = "aaaa")
        assertEquals(listOf("Mine" to true, "Theirs" to false, "Anyone" to true), data.plans.map { it.name to it.remindsHere })
        // A personal trip reminds everyone, whoever a plan is given to.
        assertTrue(collect(rows(listOf(theirs))).plans.single().remindsHere)
    }

    @Test
    fun `each stop reads in its own zone`() {
        val parisStop =
            stop.copy(
                id = UUID.randomUUID(),
                name = "Paris",
                place = place("Paris", 48.8566, 2.3522, "Europe/Paris"),
            )
        val inParis = item("Eiffel Tower", 660, zone = paris)
        val rows =
            listOf(
                TripTreeRows(
                    listOf(root, stop, parisStop),
                    mapOf(
                        root.id to emptyList(),
                        stop.id to listOf(item("Museum", 660)),
                        parisStop.id to listOf(inParis),
                    ),
                ),
            )
        val data = collect(rows)
        val museum = data.plans.first { it.name == "Museum" }
        val eiffel = data.plans.first { it.name == "Eiffel Tower" }
        assertEquals("Europe/London", museum.zoneId)
        assertEquals("Europe/Paris", eiffel.zoneId)
        assertEquals(
            london to paris,
            data.zones.getValue(stop.id.toString().lowercase()) to data.zones.getValue(parisStop.id.toString().lowercase()),
        )
    }

    @Test
    fun `a day outside the stops days is never read`() {
        val outside = item("Outside", 600, day = "2026-07-01")
        assertTrue(collect(rows(listOf(outside))).plans.isEmpty())
    }
}

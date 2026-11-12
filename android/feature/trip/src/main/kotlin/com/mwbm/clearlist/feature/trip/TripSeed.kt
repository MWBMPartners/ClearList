package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The trip the UI tests and the style gallery run on (iOS `UITestTripSeed`, ServicesTripSeed.swift): "Spring tour" with a London stop
 * of three days (four dated plans and two ideas) and a Paris stop of two days (one plan). Days count from today in London, so a test
 * reads the same ids (`day-header-<date>`) from [day]. Pure values: [build] makes the lists and plans, the debug launch hook stores them, and
 * the Compose tests draw them as they are.
 */
public object TripSeed {
    public const val TRIP_NAME: String = "Spring tour"
    public const val LONDON_NAME: String = "London"
    public const val PARIS_NAME: String = "Paris"
    public const val LONDON_DAYS: Int = 3
    public const val PARIS_DAYS: Int = 2
    public const val FIRST_DAY_OFFSET: Long = 3

    private val londonZone: ZoneId = ZoneId.of("Europe/London")
    private val parisZone: ZoneId = ZoneId.of("Europe/Paris")

    public val london: Place = Place("London", "England, United Kingdom", 51.5074, -0.1278, null, "Europe/London")
    public val paris: Place = Place("Paris", "France", 48.8566, 2.3522, null, "Europe/Paris")
    public val britishMuseum: Place = Place("British Museum", "Great Russell Street", 51.5194, -0.127, null, "Europe/London")

    /** The seed's lists and plans. */
    public class Seeded(
        public val lists: List<ClearList>,
        public val items: Map<UUID, List<ListItem>>,
    ) {
        public val root: ClearList get() = lists.first { it.name == TRIP_NAME && it.parentListId == null }
        public val londonStop: ClearList get() = lists.first { it.name == LONDON_NAME }
        public val parisStop: ClearList get() = lists.first { it.name == PARIS_NAME }
    }

    /** The seed's day [offset] (0 is its first day): [FIRST_DAY_OFFSET] days from [today] (London's local date). */
    public fun day(
        today: String,
        offset: Int,
    ): String = TripTime.parseDay(today)!!.plusDays(FIRST_DAY_OFFSET + offset).toString()

    private fun id(name: String): UUID = UUID.nameUUIDFromBytes("clearlist-trip-seed/$name".toByteArray())

    public fun build(
        today: String,
        now: Instant = Instant.now(),
        accountScope: String? = null,
        travel: Boolean = false,
    ): Seeded {
        fun noon(
            offset: Int,
            zone: ZoneId,
        ) = TripTime.noon(day(today, offset), zone)
        val root =
            ClearList(
                id = id("root"),
                name = TRIP_NAME,
                emoji = "🧭",
                listType = ListType.GENERAL,
                accentColorHex = "#2DD4BF",
                layout = TripLayout.ITINERARY,
                eventDate = noon(0, londonZone),
                eventEndDate = noon(LONDON_DAYS + PARIS_DAYS - 1, parisZone),
                backupAccountScope = accountScope,
                createdAt = now,
                updatedAt = now,
            )

        fun stop(
            name: String,
            place: Place,
            first: Int,
            last: Int,
            zone: ZoneId,
            order: Int,
        ) = ClearList(
            id = id(name),
            name = name,
            emoji = "🧭",
            listType = ListType.GENERAL,
            accentColorHex = "#2DD4BF",
            layout = TripLayout.ITINERARY,
            parentListId = root.id,
            rootListId = root.id,
            sortOrderInParent = order,
            eventDate = noon(first, zone),
            eventEndDate = noon(last, zone),
            eventPlace = place.name,
            place = place,
            isArchived = true,
            archiveReason = TripLayout.FILED_REASON,
            backupAccountScope = accountScope,
            createdAt = now,
            updatedAt = now,
        )
        val londonStop = stop(LONDON_NAME, london, 0, LONDON_DAYS - 1, londonZone, 0)
        val parisStop = stop(PARIS_NAME, paris, LONDON_DAYS, LONDON_DAYS + PARIS_DAYS - 1, parisZone, 1)

        fun plan(
            name: String,
            day: Int?,
            minute: Int?,
            duration: Int?,
            zone: ZoneId,
            order: Int,
            place: Place? = null,
            ref: String? = null,
            cost: Long? = null,
            crossedOut: Boolean = false,
        ): ListItem {
            val dayText = day?.let { day(today, it) }
            return ListItem(
                id = id("plan/$name"),
                name = name,
                category = AisleCategory.OTHER,
                sortOrder = order,
                dayDate = dayText,
                startAt = minute?.let { TripTime.instant(dayText ?: day(today, 0), it, zone) },
                durationMinutes = duration,
                place = place,
                bookingRef = ref,
                costMinor = cost,
                currency = cost?.let { "GBP" },
                crossedOutAt = if (crossedOut) now else null,
                createdAt = now,
            )
        }

        // `travel` gives more plans places, so the travel gaps (M6) have something to join (iOS `-clearlist.uiTestSeedTravel stub`,
        // ServicesTripSeed.swift:78-104): a crossed-out picnic between lunch and the Tower, and a dinner on the second day.
        fun spot(
            name: String,
            lat: Double,
            lng: Double,
        ): Place? = if (travel) Place(name, "London", lat, lng, null, "Europe/London") else null
        val londonPlans =
            listOfNotNull(
                plan("British Museum", 0, 630, 90, londonZone, 0, britishMuseum, "ABC123", 2400),
                plan("Lunch at Dishoom", 0, 780, 60, londonZone, 1, spot("Dishoom Covent Garden", 51.5128, -0.1269)),
                plan("Tower of London", 0, 900, 120, londonZone, 2, spot("Tower of London", 51.5081, -0.0759)),
                if (travel) {
                    plan("Hyde Park picnic", 0, 840, 60, londonZone, 3, spot("Hyde Park", 51.5073, -0.1657), crossedOut = true)
                } else {
                    null
                },
                plan("West End show", 1, 1170, 150, londonZone, 3, spot("Palace Theatre", 51.5133, -0.1318)),
                if (travel) {
                    plan(
                        "Dinner at Padella",
                        1,
                        1080,
                        60,
                        londonZone,
                        4,
                        spot("Padella Borough Market", 51.5055, -0.091),
                    )
                } else {
                    null
                },
                plan("Borough Market", null, null, null, londonZone, 0),
                plan("Thames walk", null, null, null, londonZone, 1),
            )
        val parisPlans = listOf(plan("Eiffel Tower", LONDON_DAYS, 660, 120, parisZone, 0))
        return Seeded(
            listOf(root, londonStop, parisStop),
            mapOf(root.id to emptyList(), londonStop.id to londonPlans, parisStop.id to parisPlans),
        )
    }
}

/** The seed's "today": the local date in London (the seed's zone) on [clock]. */
public object TripSeedDay {
    public fun today(clock: java.time.Clock): String = TripTime.localDate(clock.instant(), ZoneId.of("Europe/London"))
}

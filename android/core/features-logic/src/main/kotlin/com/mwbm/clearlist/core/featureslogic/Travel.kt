package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TripType
import com.mwbm.clearlist.core.model.WeatherCategory
import java.text.BreakIterator
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.regex.Pattern

/**
 * Text rules for spotting a trip in calendar events and shared booking text
 * (iOS `TravelParsing`): whole-word keyword matching, destination, trip type
 * and weather. Results are raw values, as on iOS.
 */
public object TravelParsing {
    // Whole-word matching

    /** Lowercased letter/digit runs joined by single spaces and padded, so a phrase normalised the same way only matches whole words. */
    public fun normalizedWords(text: String): String = " " + wordRuns(text.lowercase()).joinToString(" ") + " "

    /** Whole-word match against [normalizedWords] output: "inn" finds "Holiday Inn" but not "dinner". */
    public fun containsPhrase(
        phrase: String,
        normalizedText: String,
    ): Boolean = normalizedWords(phrase) in normalizedText

    /** Of [phrases] found (whole words), the one that appears first; the longer one when two start together. */
    public fun earliestPhrase(
        phrases: Iterable<String>,
        normalizedText: String,
    ): String? =
        phrases
            .mapNotNull { phrase -> normalizedText.indexOf(normalizedWords(phrase)).takeIf { it >= 0 }?.let { phrase to it } }
            .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.graphemeCount() }.thenBy { it.first })
            ?.first

    /** Runs of letters and digits, each user-perceived character judged by its first code point (Swift `Character.isLetter`/`isNumber`). */
    private fun wordRuns(text: String): List<String> {
        val runs = mutableListOf<String>()
        val run = StringBuilder()
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var start = characters.first()
        var end = characters.next()
        while (end != BreakIterator.DONE) {
            val character = text.substring(start, end)
            if (isLetterOrNumber(character.codePointAt(0))) {
                run.append(character)
            } else if (run.isNotEmpty()) {
                runs += run.toString()
                run.clear()
            }
            start = end
            end = characters.next()
        }
        if (run.isNotEmpty()) runs += run.toString()
        return runs
    }

    private fun isLetterOrNumber(codePoint: Int): Boolean =
        Character.isLetter(codePoint) ||
            when (Character.getType(codePoint).toByte()) {
                Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
                else -> false
            }

    // Travel detection

    private val airlineKeywords =
        setOf(
            "american airlines",
            "delta air",
            "united airlines",
            "southwest",
            "jetblue",
            "british airways",
            "lufthansa",
            "emirates",
            "ryanair",
            "easyjet",
            "air france",
            "klm",
            "qantas",
            "singapore airlines",
            "cathay pacific",
            "alaska airlines",
            "spirit airlines",
            "frontier airlines",
            "air canada",
            "turkish airlines",
            "iberia",
            "virgin atlantic",
            "hawaiian airlines",
            "air new zealand",
            "swiss international",
            "austrian airlines",
            "tap portugal",
            "icelandair",
            "norwegian air",
            "wizz air",
            "vueling",
            "aer lingus",
            "finnair",
            "scandinavian airlines",
        )

    private val hotelKeywords =
        setOf(
            "hotel",
            "airbnb",
            "booking.com",
            "marriott",
            "hilton",
            "hyatt",
            "resort",
            "check-in",
            "check-out",
            "accommodation",
            "hostel",
            "motel",
            "inn",
            "lodge",
            "b&b",
            "bed and breakfast",
            "vrbo",
            "intercontinental",
            "sheraton",
            "westin",
            "radisson",
            "best western",
            "holiday inn",
            "four seasons",
            "ritz-carlton",
            "w hotel",
        )

    private val travelKeywords =
        setOf(
            "flight",
            "fly",
            "flying",
            "departure",
            "arrival",
            "boarding",
            "terminal",
            "gate",
            "layover",
            "cruise",
            "road trip",
            "vacation",
            "holiday",
            "trip to",
            "travel to",
            "traveling to",
            "travelling to",
            "itinerary",
            "booking confirmation",
            "reservation",
            "boarding pass",
            "e-ticket",
            "passenger",
            "round trip",
        )

    /** Every airline, hotel and travel word, normalised once ([isTravelText] runs per calendar event). */
    private val travelWords: List<String> = (airlineKeywords + hotelKeywords + travelKeywords).map { normalizedWords(it) }

    /** Airport codes and their cities; codes also mark text as travel. */
    private val airportCodeToCity =
        mapOf(
            "LAX" to "Los Angeles",
            "JFK" to "New York",
            "LHR" to "London",
            "CDG" to "Paris",
            "NRT" to "Tokyo",
            "SFO" to "San Francisco",
            "ORD" to "Chicago",
            "DXB" to "Dubai",
            "SIN" to "Singapore",
            "HKG" to "Hong Kong",
            "ATL" to "Atlanta",
            "DFW" to "Dallas",
            "DEN" to "Denver",
            "MIA" to "Miami",
            "SEA" to "Seattle",
            "BOS" to "Boston",
            "PHX" to "Phoenix",
            "IAH" to "Houston",
            "MSP" to "Minneapolis",
            "DTW" to "Detroit",
            "EWR" to "New York",
            "FLL" to "Fort Lauderdale",
            "MCO" to "Orlando",
            "LAS" to "Las Vegas",
            "SAN" to "San Diego",
            "AMS" to "Amsterdam",
            "FRA" to "Frankfurt",
            "MUC" to "Munich",
            "BCN" to "Barcelona",
            "MAD" to "Madrid",
            "FCO" to "Rome",
            "MXP" to "Milan",
            "LIS" to "Lisbon",
            "IST" to "Istanbul",
            "BKK" to "Bangkok",
            "ICN" to "Seoul",
            "HND" to "Tokyo",
            "PEK" to "Beijing",
            "PVG" to "Shanghai",
            "SYD" to "Sydney",
            "MEL" to "Melbourne",
            "AKL" to "Auckland",
            "GRU" to "Sao Paulo",
            "MEX" to "Mexico City",
            "BOG" to "Bogota",
            "SCL" to "Santiago",
            "LIM" to "Lima",
            "CUN" to "Cancun",
            "YYZ" to "Toronto",
            "YVR" to "Vancouver",
            "HNL" to "Honolulu",
        )

    /** Airport codes in [text], in order. Only capitals count, so "man" or "sin" in prose don't trigger a trip. */
    private fun airportCodes(text: String): List<String> = letterRuns(text).filter { it in airportCodeToCity }

    private fun letterRuns(text: String): List<String> {
        val runs = mutableListOf<String>()
        val run = StringBuilder()
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var start = characters.first()
        var end = characters.next()
        while (end != BreakIterator.DONE) {
            val character = text.substring(start, end)
            if (Character.isLetter(character.codePointAt(0))) {
                run.append(character)
            } else if (run.isNotEmpty()) {
                runs += run.toString()
                run.clear()
            }
            start = end
            end = characters.next()
        }
        if (run.isNotEmpty()) runs += run.toString()
        return runs
    }

    private fun airportCities(text: String): List<String> = airportCodes(text).mapNotNull(airportCodeToCity::get)

    /** Calendar detection: any travel word, airline, hotel or airport code. [text] keeps its case for the code check. */
    public fun isTravelText(text: String): Boolean {
        val words = normalizedWords(text)
        return travelWords.any { it in words } || airportCities(text).isNotEmpty()
    }

    /** Phrases naming where a trip goes; [destination] reads the place after them. */
    public val tripPhrases: List<String> =
        listOf("trip to ", "travel to ", "traveling to ", "travelling to ", "flying to ", "flight to ", "headed to ")

    /** [tripPhrases] as case-insensitive patterns, compiled once (they're immutable and thread-safe). */
    private val tripPhrasePatterns: List<Pattern> =
        tripPhrases.map { Pattern.compile(Pattern.quote(it), Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE) }

    /** Travel words common in everyday shared text: they only back up another sign. */
    private val ambiguousKeywords = setOf("check-in", "check-out", "southwest", "headed to ")

    /**
     * Stricter than [isTravelText], for shared text (recipes say "holiday" too):
     * a strong sign (trip phrase, airline, hotel) or two different weaker ones,
     * at least one of them not an everyday phrase.
     */
    public fun isLikelyBooking(text: String): Boolean {
        val words = normalizedWords(text)
        val strong =
            tripPhrases.filter { it !in ambiguousKeywords } + (airlineKeywords - ambiguousKeywords) + (hotelKeywords - ambiguousKeywords)
        if (strong.any { containsPhrase(it, words) }) return true
        val weak = travelKeywords.count { containsPhrase(it, words) } + airportCodes(text).toSet().size
        val everyday = ambiguousKeywords.count { containsPhrase(it, words) }
        return weak >= 1 && weak + everyday >= 2
    }

    // Destination

    private val newlines = Regex("[\n\u000B\u000C\r\u0085\u2028\u2029]")

    /**
     * The place after the earliest "trip to" / "flight to"…, else the known
     * destination named first, else the first airport code's city; null when
     * the text names none. Searches [text] itself, so a character whose
     * lowercase is longer ("İ") can't shift the match.
     */
    public fun destination(text: String): String? {
        val matches =
            tripPhrasePatterns
                .mapNotNull { pattern ->
                    pattern
                        .matcher(text)
                        .takeIf { it.find() }
                        ?.let {
                            it.start() to
                                it.end()
                        }
                }.sortedBy { it.first }
        for ((_, end) in matches) {
            val after = text.substring(end)
            val firstLine = after.split(newlines).first()
            val beforePunctuation = firstLine.trim().takeWhile { !isPunctuation(it) }
            val words =
                beforePunctuation
                    .trim()
                    .split(" ")
                    .filter { it.isNotEmpty() }
                    .take(3)
                    .joinToString(" ")
            if (words.isNotEmpty()) return words
        }
        earliestPhrase(destinationWeather.keys, normalizedWords(text))?.let { return it }
        return airportCities(text).firstOrNull()
    }

    /** Unicode punctuation (Swift `CharacterSet.punctuationCharacters`: categories P*). */
    private fun isPunctuation(char: Char): Boolean =
        when (Character.getType(char).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
            -> true
            else -> false
        }

    // Trip type

    /** [TripType] raw values and the words that suggest them, checked in order. */
    public val tripTypeKeywords: List<Pair<List<String>, String>> =
        listOf(
            listOf("beach", "resort", "surf", "snorkel", "island", "coastal") to "beach",
            listOf("conference", "meeting", "office", "business", "seminar", "workshop", "corporate") to "business",
            listOf("hike", "hiking", "trek", "trekking", "climb", "climbing", "adventure", "expedition") to "adventure",
            listOf("ski", "skiing", "snowboard", "snowboarding", "slopes", "snow", "winter sport") to "ski",
            listOf("camp", "camping", "tent", "trail", "backpack", "wilderness") to "camping",
            listOf("cruise", "ship", "sail", "sailing", "ocean liner") to "cruise",
            listOf("road trip", "drive", "driving", "cross country") to "roadTrip",
            listOf("family", "kids", "children", "disney", "theme park", "amusement") to "family",
        )

    /** The [TripType] raw value [text] suggests; "city" when nothing matches. */
    public fun tripTypeRaw(text: String): String {
        val words = normalizedWords(text)
        return tripTypeKeywords.firstOrNull { (keywords, _) -> keywords.any { containsPhrase(it, words) } }?.second ?: "city"
    }

    // Weather

    /** Known destinations and their [WeatherCategory] raw values. */
    public val destinationWeather: Map<String, String> =
        buildMap {
            listOf(
                "Hawaii",
                "Honolulu",
                "Maui",
                "Bali",
                "Cancun",
                "Maldives",
                "Thailand",
                "Bangkok",
                "Phuket",
                "Caribbean",
                "Jamaica",
                "Bahamas",
                "Miami",
                "Puerto Rico",
                "Fiji",
                "Costa Rica",
                "Barbados",
            ).forEach { put(it, "tropical") }
            listOf(
                "Los Angeles",
                "Barcelona",
                "Greece",
                "Athens",
                "Dubai",
                "Sydney",
                "Austin",
                "San Diego",
                "Phoenix",
                "Las Vegas",
                "Lisbon",
                "Rome",
                "Naples",
                "Tel Aviv",
                "Marrakech",
                "Cairo",
                "Orlando",
            ).forEach { put(it, "warm") }
            listOf(
                "London",
                "Paris",
                "San Francisco",
                "Seattle",
                "Tokyo",
                "Amsterdam",
                "Berlin",
                "Melbourne",
                "Vancouver",
                "Portland",
                "Milan",
                "Madrid",
                "Toronto",
                "Seoul",
                "Dublin",
                "Brussels",
            ).forEach { put(it, "mild") }
            listOf(
                "New York",
                "Chicago",
                "Iceland",
                "Reykjavik",
                "Stockholm",
                "Copenhagen",
                "Oslo",
                "Helsinki",
                "Munich",
                "Vienna",
                "Zurich",
                "Edinburgh",
                "Moscow",
                "Montreal",
                "Denver",
                "Minneapolis",
            ).forEach { put(it, "cold") }
            listOf("Alaska", "Anchorage", "Fairbanks", "Tromsø", "Svalbard", "Rovaniemi").forEach { put(it, "arctic") }
        }

    /** The [WeatherCategory] raw value for a known destination, else a northern-hemisphere guess from the month. */
    public fun weatherRaw(
        destination: String,
        month: Int,
    ): String {
        earliestPhrase(destinationWeather.keys, normalizedWords(destination))?.let { place -> destinationWeather[place]?.let { return it } }
        return when (month) {
            6, 7, 8 -> "warm"
            12, 1, 2 -> "cold"
            else -> "mild"
        }
    }
}

/**
 * A trip suggested from the calendar or shared booking text (iOS `DetectedTrip`).
 * Types are stored raw, read leniently ("Road trip" → road trip).
 */
public data class DetectedTrip(
    val id: UUID = UUID.randomUUID(),
    val destination: String,
    val startDate: Instant,
    val endDate: Instant,
    val tripTypeRaw: String = TripType.GENERAL.raw,
    val weatherCategoryRaw: String = WeatherCategory.MILD.raw,
    /** "calendar" or "shareSheet". */
    val source: String = "calendar",
    /** The calendar event, for de-duplication. */
    val calendarEventId: String? = null,
    val isDismissed: Boolean = false,
    val isConvertedToList: Boolean = false,
    val convertedListId: UUID? = null,
    val detectedAt: Instant = Instant.now(),
    val rawText: String? = null,
) {
    val tripType: TripType get() = TravelDetection.lenient(tripTypeRaw, TripType.entries) { it.raw } ?: TripType.GENERAL
    val weatherCategory: WeatherCategory get() =
        TravelDetection.lenient(weatherCategoryRaw, WeatherCategory.entries) { it.raw }
            ?: WeatherCategory.MILD

    /** Whole calendar days, at least one. */
    public fun durationDays(zone: ZoneId = ZoneId.systemDefault()): Int =
        maxOf(1, ChronoUnit.DAYS.between(startDate.atZone(zone), endDate.atZone(zone)).toInt())
}

/** The calendar side of trip detection (iOS `TravelDetectionService`'s text rules). */
public object TravelDetection {
    public const val UNKNOWN_DESTINATION: String = "Unknown Destination"

    public fun extractDestination(text: String): String = TravelParsing.destination(text) ?: UNKNOWN_DESTINATION

    public fun inferTripType(text: String): TripType = TripType.fromRaw(TravelParsing.tripTypeRaw(text)) ?: TripType.CITY

    public fun inferWeather(
        destination: String,
        month: Int,
    ): WeatherCategory = WeatherCategory.fromRaw(TravelParsing.weatherRaw(destination, month)) ?: WeatherCategory.MILD

    /** All-day entries with no location that fit in one day ("Bank Holiday", "Book flights") are observances, not trips. */
    public fun isDayMarker(
        isAllDay: Boolean,
        location: String,
        start: Instant,
        end: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean = isAllDay && location.isBlank() && ChronoUnit.DAYS.between(start.atZone(zone), end.atZone(zone)) < 1

    /** A calendar event as a trip suggestion, or null when it isn't travel. */
    public fun trip(
        title: String?,
        location: String?,
        notes: String?,
        start: Instant,
        end: Instant?,
        isAllDay: Boolean,
        eventId: String?,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): DetectedTrip? {
        val endDate = maxOf(end ?: start.atZone(zone).plusDays(3).toInstant(), start)
        if (isDayMarker(isAllDay, location.orEmpty(), start, endDate, zone)) return null
        val combined = "${title.orEmpty()} ${location.orEmpty()} ${notes.orEmpty()}"
        if (!TravelParsing.isTravelText(combined)) return null
        val destination = extractDestination(combined)
        return DetectedTrip(
            destination = destination,
            startDate = start,
            endDate = endDate,
            tripTypeRaw = inferTripType(combined).raw,
            weatherCategoryRaw = inferWeather(destination, start.atZone(zone).monthValue).raw,
            calendarEventId = eventId,
            detectedAt = now,
            rawText = combined,
        )
    }

    /** Calendar trips never suggested before, in any state, one per event (recurring occurrences share an id). */
    public fun unseenTrips(
        trips: List<DetectedTrip>,
        knownEventIds: Set<String>,
    ): List<DetectedTrip> {
        val seen = knownEventIds.toMutableSet()
        return trips.filter { trip -> trip.calendarEventId?.let(seen::add) ?: false }
    }

    /** A case matching [text] ignoring case, spaces and punctuation, as Siri and Shortcuts pass free text. */
    public fun <T> lenient(
        text: String,
        cases: List<T>,
        raw: (T) -> String,
    ): T? {
        fun key(value: String) = value.lowercase().filter { it.isLetterOrDigit() }
        val wanted = key(text)
        return cases.firstOrNull { key(raw(it)) == wanted }
    }
}

/** Packing lists from a trip's length, weather and kind (iOS `PackingListGenerator`). */
public object PackingListGenerator {
    public data class PackItem(
        val name: String,
        val quantity: Double = 1.0,
    )

    /** Trip length the generator plans for; Siri can pass any number of days. */
    public val dayRange: IntRange = 1..60

    /** The new packing list and its items; [customEmoji] is the user's saved emoji for a name, if any. */
    public fun generate(
        trip: DetectedTrip,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
        customEmoji: (String) -> String? = { null },
    ): Pair<ClearList, List<ListItem>> {
        val list =
            ClearList(
                name = "Trip to ${trip.destination}",
                emoji = trip.tripType.emoji,
                listType = ListType.PACKING,
                accentColorHex = "#007AFF",
                createdAt = now,
                updatedAt = now,
            )
        val items =
            items(trip.durationDays(zone), trip.weatherCategory, trip.tripType).mapIndexed { order, item ->
                ListItem(
                    name = item.name,
                    emoji = customEmoji(item.name).orEmpty(),
                    quantity = item.quantity,
                    unit = ItemUnit.EACH.raw,
                    sortOrder = order,
                )
            }
        return list to items
    }

    /** Essentials, clothing, weather, trip-kind and long-trip items, each name once. */
    public fun items(
        days: Int,
        weather: WeatherCategory,
        tripType: TripType,
    ): List<PackItem> {
        val clamped = days.coerceIn(dayRange)
        val items = coreEssentials(clamped) + clothing(clamped, tripType) + weatherItems(weather) + tripTypeItems(tripType)
        return deduplicated(if (clamped > 5) items + longTripExtras else items)
    }

    /** Keeps the first occurrence of each name (ignoring case) with the largest quantity asked for. */
    public fun deduplicated(items: List<PackItem>): List<PackItem> {
        val result = mutableListOf<PackItem>()
        val indexByName = HashMap<String, Int>()
        for (item in items) {
            val key = item.name.lowercase()
            val index = indexByName[key]
            if (index != null) {
                result[index] = PackItem(result[index].name, maxOf(result[index].quantity, item.quantity))
            } else {
                indexByName[key] = result.size
                result += item
            }
        }
        return result
    }

    private fun p(
        name: String,
        quantity: Double = 1.0,
    ) = PackItem(name, quantity)

    /** Underwear and socks: one a day plus a spare, at most 10 (long trips add laundry items). */
    private fun coreEssentials(days: Int): List<PackItem> {
        val daily = minOf(days + 1, 10).toDouble()
        return listOf(
            p("Passport"),
            p("Phone Charger"),
            p("Wallet"),
            p("Keys"),
            p("Headphones"),
            p("Medications"),
            p("Toothbrush"),
            p("Toothpaste"),
            p("Deodorant"),
            p("Shampoo"),
            p("Underwear", daily),
            p("Socks", daily),
            p("Pajamas"),
            p("Travel Pillow"),
        )
    }

    private fun clothing(
        days: Int,
        tripType: TripType,
    ): List<PackItem> =
        buildList {
            add(p("T-Shirts", maxOf(2, (days + 1) / 2).toDouble()))
            add(p("Pants", maxOf(1, (days + 2) / 3).toDouble()))
            if (tripType == TripType.BUSINESS) add(p("Dress Shirts", minOf(days, 5).toDouble()))
        }

    private fun weatherItems(weather: WeatherCategory): List<PackItem> =
        when (weather) {
            WeatherCategory.TROPICAL, WeatherCategory.WARM ->
                listOf(
                    p("Sunscreen"),
                    p("Sunglasses"),
                    p("Swimsuit"),
                    p("Flip Flops"),
                    p("Hat"),
                    p("Aloe Vera"),
                    p("Beach Towel"),
                    p("Shorts", 3.0),
                    p("Tank Tops", 2.0),
                )
            WeatherCategory.MILD -> listOf(p("Light Jacket"), p("Umbrella"), p("Layers"), p("Comfortable Shoes"), p("Sunglasses"))
            WeatherCategory.COLD ->
                listOf(
                    p("Winter Jacket"),
                    p("Gloves"),
                    p("Scarf"),
                    p("Beanie"),
                    p("Thermal Underwear"),
                    p("Warm Socks", 3.0),
                    p("Boots"),
                    p("Lip Balm"),
                )
            WeatherCategory.ARCTIC ->
                listOf(
                    p("Heavy Winter Jacket"),
                    p("Insulated Gloves"),
                    p("Scarf"),
                    p("Beanie"),
                    p("Thermal Underwear", 2.0),
                    p("Warm Socks", 5.0),
                    p("Insulated Boots"),
                    p("Lip Balm"),
                    p("Hand Warmers"),
                    p("Neck Gaiter"),
                )
        }

    private fun tripTypeItems(tripType: TripType): List<PackItem> =
        when (tripType) {
            TripType.BEACH -> listOf(p("Snorkel Gear"), p("Beach Bag"), p("Waterproof Phone Case"), p("Cover-Up"), p("Sand-Free Towel"))
            TripType.BUSINESS -> listOf(p("Laptop"), p("Business Cards"), p("Blazer"), p("Dress Shoes"), p("Portfolio"), p("Iron"))
            TripType.ADVENTURE ->
                listOf(
                    p("Hiking Boots"),
                    p("Backpack"),
                    p("Water Bottle"),
                    p("First Aid Kit"),
                    p("Flashlight"),
                    p("Quick-Dry Clothes", 2.0),
                )
            TripType.SKI ->
                listOf(
                    p("Ski Pass"),
                    p("Goggles"),
                    p("Thermal Base Layer"),
                    p("Hand Warmers"),
                    p("Toe Warmers"),
                    p("Neck Gaiter"),
                )
            TripType.CAMPING -> listOf(p("Tent"), p("Sleeping Bag"), p("Lantern"), p("Bug Spray"), p("Fire Starter"), p("Camp Stove"))
            TripType.CRUISE -> listOf(p("Formal Outfit"), p("Seasickness Medicine"), p("Lanyard for Card"), p("Power Strip"), p("Swimsuit"))
            TripType.ROAD_TRIP -> listOf(p("Snacks"), p("Car Phone Mount"), p("Cooler"), p("Blanket"), p("Portable Charger"))
            TripType.FAMILY -> listOf(p("Snacks"), p("Entertainment for Kids"), p("First Aid Kit"), p("Extra Charger"), p("Wet Wipes"))
            TripType.CITY, TripType.GENERAL ->
                listOf(
                    p("Comfortable Walking Shoes"),
                    p("Day Bag"),
                    p("Portable Charger"),
                    p("Reusable Water Bottle"),
                )
        }

    private val longTripExtras = listOf(p("Laundry Bag"), p("Stain Remover"), p("Travel Detergent"))
}

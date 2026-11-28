package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TemperatureUnit
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherCategory
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Weather on holiday lists (holiday plan M4, docs/plans/designs/M4-places-weather.md §3.7, §4.3, §4.6): the condition
 * table, the request for a trip's local days, the wording and packing suggestions from the forecast. Ports of iOS
 * `WeatherTests` (ClearlistTests/WeatherTests.swift), under the same names. The locale and number answers are pinned
 * for ART too (`:compat:device`).
 */
class WeatherTest {
    private val gb = Locale.UK
    private val london = ZoneId.of("Europe/London")
    private val madrid = ZoneId.of("Europe/Madrid")

    /** 7 November 2026, 10:00 in London and 11:00 in Barcelona (WeatherTests.swift:30-31). */
    private val start = Instant.parse("2026-11-07T10:00:00Z")

    private val apple =
        WeatherAttribution(
            "Apple Weather",
            "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png",
            "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png",
            "https://weatherkit.apple.com/legal-attribution.html",
        )

    private fun utc(text: String) = Instant.parse(text)

    /** Port of iOS `WeatherTests.everyConditionHasASymbolAndAName` (WeatherTests.swift:206-230). */
    @Test
    fun `every condition has a symbol and a name`() {
        assertEquals(34, WeatherConditions.table.size)
        for ((code, entry) in WeatherConditions.table) {
            assertTrue(code.all { it in 'A'..'Z' || it in 'a'..'z' }, code)
            assertTrue(entry.symbol.isNotEmpty() && entry.name.isNotEmpty(), code)
            assertEquals(entry.symbol, WeatherConditions.symbol(code))
            assertEquals(entry.name, WeatherConditions.name(code))
            assertEquals(entry.nightSymbol ?: entry.symbol, WeatherConditions.symbol(code, night = true))
        }
        assertEquals("Partly Cloudy", WeatherConditions.name("PartlyCloudy"))
        assertEquals("cloud.heavyrain.fill", WeatherConditions.symbol("HeavyRain"))
        assertEquals("Tropical Storm", WeatherConditions.name("TropicalStorm"))
        for (unknown in listOf("Unknown", "Snowstorm", "")) {
            assertEquals("Changeable", WeatherConditions.name(unknown))
            assertEquals("cloud.sun.fill", WeatherConditions.symbol(unknown))
            assertEquals("cloud.sun.fill", WeatherConditions.symbol(unknown, night = true))
        }
        // Night variants are for the clear and partly cloudy codes only.
        assertEquals("moon.stars.fill", WeatherConditions.symbol("Clear", night = true))
        assertEquals("cloud.moon.fill", WeatherConditions.symbol("MostlyClear", night = true))
        assertEquals("cloud.moon.fill", WeatherConditions.symbol("PartlyCloudy", night = true))
        assertEquals("cloud.rain.fill", WeatherConditions.symbol("Rain", night = true))
        assertEquals(3, WeatherConditions.table.values.count { it.nightSymbol != null })
        assertEquals("drop.fill", WeatherConditions.RAIN_SYMBOL)
    }

    /** Port of iOS `WeatherTests.weatherRequestCoversTheTripsLocalDays` (WeatherTests.swift:234-288). */
    @Test
    fun `weather request covers the trip's local days`() {
        val tokyo = Place(name = "Tokyo", latitude = 35.6764225, longitude = 139.650027, timeZoneId = "Asia/Tokyo")
        // A London 23:30 start is the next morning in Tokyo.
        val late = assertNotNull(WeatherRequest.trip(tokyo, utc("2026-11-20T23:30:00Z"), null, start, london))
        assertEquals("2026-11-21" to "2026-11-21", late.from to late.to)
        assertEquals(35.68 to 139.65, late.latitude to late.longitude)
        assertEquals("Asia/Tokyo", late.timeZoneId)

        val londonPlace = Place(name = "London", latitude = 51.50735095, longitude = -0.12775829, timeZoneId = "Europe/London")
        // At most 31 days.
        val long = assertNotNull(WeatherRequest.trip(londonPlace, utc("2026-11-20T09:00:00Z"), utc("2027-01-20T09:00:00Z"), start, london))
        assertEquals("2026-11-20" to "2026-12-20", long.from to long.to)
        assertEquals(51.51 to -0.13, long.latitude to long.longitude)
        // Under way: from today.
        val underway =
            assertNotNull(WeatherRequest.trip(londonPlace, utc("2026-11-01T09:00:00Z"), utc("2026-11-10T09:00:00Z"), start, london))
        assertEquals("2026-11-07" to "2026-11-10", underway.from to underway.to)
        // Over, or more than 365 days out: none.
        assertNull(WeatherRequest.trip(londonPlace, utc("2026-10-01T09:00:00Z"), utc("2026-10-05T09:00:00Z"), start, london))
        assertNull(WeatherRequest.trip(londonPlace, utc("2026-11-06T09:00:00Z"), null, start, london))
        assertNotNull(WeatherRequest.trip(londonPlace, utc("2027-11-07T09:00:00Z"), null, start, london))
        assertNull(WeatherRequest.trip(londonPlace, utc("2027-11-08T09:00:00Z"), null, start, london))

        // The body: rounded coordinates, the dates, the zone when the place has one.
        val body = long.body("en-GB")
        assertEquals(JsonPrimitive("days"), body["op"])
        assertEquals(JsonPrimitive(51.51), body["lat"])
        assertEquals(JsonPrimitive(-0.13), body["lng"])
        assertEquals(JsonPrimitive("2026-11-20"), body["from"])
        assertEquals(JsonPrimitive("2026-12-20"), body["to"])
        assertEquals(JsonPrimitive("Europe/London"), body["tz"])
        assertEquals(JsonPrimitive("en-GB"), body["lang"])
        val zoneless =
            assertNotNull(WeatherRequest.trip(Place(name = "Sea", latitude = 0.005, longitude = -0.004), start, null, start, london))
        assertNull(zoneless.body("en-GB")["tz"])
        assertEquals(0.01 to 0.0, zoneless.latitude to zoneless.longitude)
        assertEquals(JsonPrimitive("hours"), zoneless.hoursBody("2026-11-07", "en-GB")["op"])
        assertEquals(JsonPrimitive("2026-11-07"), zoneless.hoursBody("2026-11-07", "en-GB")["date"])
        assertEquals(0.0, WeatherRequest.rounded(-0.004))
        assertTrue(1.0 / WeatherRequest.rounded(-0.004) > 0, "-0 becomes +0")
        assertEquals(2.13, WeatherRequest.rounded(2.125))
        assertEquals(-2.13, WeatherRequest.rounded(-2.125))
        assertEquals(2.17, WeatherRequest.rounded(2.175)) // 2.17499… in binary, as the server's round(v, 2) has it
        // The language for Apple's attribution, Hebrew in its modern form.
        assertEquals("en-GB", WeatherRequest.language(gb))
        assertEquals("he-IL", WeatherRequest.language(Locale.forLanguageTag("he-IL")))
        assertEquals("en", WeatherRequest.language(Locale.ROOT))

        // A list: its effective place, its start and its effective end; a legacy text place gives none.
        var list =
            ClearList(name = "Barcelona", listType = ListType.PACKING)
                .copy(eventDate = utc("2026-11-20T09:00:00Z"), eventEndDate = utc("2026-11-23T09:00:00Z"), eventPlace = "Barcelona")
        assertNull(WeatherRequest.forList(list, start, london))
        list = list.copy(place = Place(name = "Barcelona", latitude = 41.3874, longitude = 2.1686, timeZoneId = "Europe/Madrid"))
        val request = assertNotNull(WeatherRequest.forList(list, start, london))
        assertEquals("2026-11-20" to "2026-11-23", request.from to request.to)
        list = list.copy(eventEndDate = utc("2026-11-19T09:00:00Z")) // before the start: no end
        assertEquals("2026-11-20", WeatherRequest.forList(list, start, london)?.to)
        list = list.copy(eventDate = null)
        assertNull(WeatherRequest.forList(list, start, london))
    }

    /**
     * Port of iOS `WeatherTests.temperatureFollowsTheLocaleUnlessOverridden` (WeatherTests.swift:292-303), plus the
     * regional preference Android 14 adds as the locale's `mu` extension.
     */
    @Test
    fun `temperature follows the locale unless overridden`() {
        val us = Locale.US
        assertTrue(TemperatureUnit.AUTO.resolved(TemperaturePreference.prefersFahrenheit(us)))
        assertFalse(TemperatureUnit.AUTO.resolved(TemperaturePreference.prefersFahrenheit(gb)))
        assertFalse(TemperatureUnit.CELSIUS.resolved(TemperaturePreference.prefersFahrenheit(us)))
        assertTrue(TemperatureUnit.FAHRENHEIT.resolved(TemperaturePreference.prefersFahrenheit(gb)))
        assertTrue(TemperaturePreference.prefersFahrenheit(Locale.forLanguageTag("en-GB-u-mu-fahrenhe")))
        assertFalse(TemperaturePreference.prefersFahrenheit(Locale.forLanguageTag("en-US-u-mu-celsius")))
        assertFalse(TemperaturePreference.prefersFahrenheit(Locale.forLanguageTag("en-US-u-mu-kelvin")))
        assertTrue(TemperaturePreference.prefersFahrenheit(Locale.forLanguageTag("es-PR")))
        assertEquals(TemperatureUnit.FAHRENHEIT, TemperatureUnit.fromRaw("fahrenheit"))
        assertEquals(TemperatureUnit.AUTO, TemperatureUnit.fromRaw("kelvin"))
        assertEquals(TemperatureUnit.AUTO, TemperatureUnit.fromRaw(""))
        assertEquals(listOf("auto", "celsius", "fahrenheit"), TemperatureUnit.entries.map { it.raw })
    }

    /** Port of iOS `WeatherTests.degreesRoundHalfAwayFromZero` (WeatherTests.swift:305-314). */
    @Test
    fun `degrees round half away from zero`() {
        assertEquals("3°", TemperatureText.degrees(2.5, fahrenheit = false, locale = gb))
        assertEquals("-3°", TemperatureText.degrees(-2.5, fahrenheit = false, locale = gb))
        assertEquals("21°", TemperatureText.degrees(21.04, fahrenheit = false, locale = gb))
        assertEquals("0°", TemperatureText.degrees(-0.4, fahrenheit = false, locale = gb))
        assertEquals("99°", TemperatureText.degrees(37.0, fahrenheit = true, locale = gb))
        assertEquals("-40°", TemperatureText.degrees(-40.0, fahrenheit = true, locale = gb))
        assertEquals("–°", TemperatureText.degrees(Double.NaN, fahrenheit = false, locale = gb))
        // The reader's digits, where the locale asks for them.
        assertEquals("١٨°", TemperatureText.degrees(18.0, fahrenheit = false, locale = Locale.forLanguageTag("ar-EG-u-nu-arab")))
    }

    /** Port of iOS `WeatherTests.chipLabelsReadTheWholeDay` (WeatherTests.swift:316-333). */
    @Test
    fun `chip labels read the whole day`() {
        val forecast =
            WeatherDay(date = "2026-11-21", condition = "PartlyCloudy", highC = 18.4, lowC = 11.0, precipChance = 40, hours = true)
        assertEquals(
            "Saturday 21 November, Partly Cloudy, high 18°, low 11°, 40% chance of rain",
            WeatherText.dayLabel(forecast, fahrenheit = false, locale = gb),
        )
        assertEquals(
            "Saturday 21 November, Partly Cloudy, high 65°, low 52°, 40% chance of rain",
            WeatherText.dayLabel(forecast, fahrenheit = true, locale = gb),
        )
        val typical =
            WeatherDay(
                date = "2026-12-02",
                isTypical = true,
                condition = "Snowstorm",
                highC = 3.5,
                lowC = -2.5,
                precipChance = 9,
                samples = 3,
            )
        assertEquals(
            "Wednesday 2 December, Changeable, high 4°, low -3°, typical for this time of year",
            WeatherText.dayLabel(typical, fahrenheit = false, locale = gb),
        )
        assertEquals("Saturday 21 November", WeatherText.longDate("2026-11-21", gb))
        assertEquals("Sat 21", WeatherText.shortDay("2026-11-21", gb))
        assertEquals("not a date", WeatherText.longDate("not a date", gb))
        assertFalse(WeatherText.showsRain(9))
        assertTrue(WeatherText.showsRain(10))
        assertEquals("08:00", WeatherText.hour(utc("2026-11-21T07:00:00Z"), madrid, gb, use24Hour = true))
        assertEquals("08", WeatherText.hourId(utc("2026-11-21T07:00:00Z"), madrid))
    }

    /** Port of iOS `WeatherTests.stripShowsOnlyWithDaysAndTheMark` (WeatherTests.swift:546-556). */
    @Test
    fun `strip shows only with days and the mark`() {
        val forecast =
            WeatherForecast(
                "Europe/Madrid",
                listOf(
                    WeatherDay(date = "2026-11-06", condition = "Clear", highC = 20.0, lowC = 12.0, precipChance = 0),
                    WeatherDay(date = "2026-11-07", condition = "Rain", highC = 16.0, lowC = 10.0, precipChance = 80),
                ),
                apple,
                10_800,
            )
        assertNull(WeatherStripContent.days(null, hasMark = true, today = "2026-11-07"))
        assertNull(WeatherStripContent.days(forecast, hasMark = false, today = "2026-11-07"))
        assertNull(WeatherStripContent.days(forecast, hasMark = true, today = "2026-11-08"))
        assertEquals(listOf("2026-11-07"), WeatherStripContent.days(forecast, hasMark = true, today = "2026-11-07")?.map { it.date })
        assertEquals(2, WeatherStripContent.days(forecast, hasMark = true, today = "2026-11-01")?.size)
    }

    private fun days(vararg highs: Double): List<WeatherDay> =
        highs.mapIndexed {
            index,
            high,
            ->
            WeatherDay(date = "2026-11-${10 + index}", condition = "Clear", highC = high, lowC = 0.0, precipChance = 0)
        }

    /** Port of iOS `WeatherTests.packingWeatherCategoryComesFromTheForecast` (WeatherTests.swift:619-641). */
    @Test
    fun `packing weather category comes from the forecast`() {
        assertNull(PackingWeather.category(emptyList()))
        assertEquals(WeatherCategory.TROPICAL, PackingWeather.category(days(30.0)))
        assertEquals(WeatherCategory.WARM, PackingWeather.category(days(29.9)))
        assertEquals(WeatherCategory.WARM, PackingWeather.category(days(20.0)))
        assertEquals(WeatherCategory.MILD, PackingWeather.category(days(19.9)))
        assertEquals(WeatherCategory.MILD, PackingWeather.category(days(10.0)))
        assertEquals(WeatherCategory.COLD, PackingWeather.category(days(9.9)))
        assertEquals(WeatherCategory.COLD, PackingWeather.category(days(0.0)))
        assertEquals(WeatherCategory.ARCTIC, PackingWeather.category(days(-0.1)))
        assertEquals(WeatherCategory.TROPICAL, PackingWeather.category(days(34.0, 26.0))) // the mean, 30
        assertEquals(WeatherCategory.WARM, PackingWeather.category(days(34.0, 25.8)))
        assertEquals(WeatherCategory.TROPICAL, PackingWeather.category(listOf(days(31.0)[0].copy(isTypical = true))))
        assertFalse(PackingWeather.isRainy(days(20.0)))
        assertTrue(PackingWeather.isRainy(listOf(days(20.0)[0].copy(precipChance = 50))))
    }

    /** Port of iOS `WeatherTests.packingChipsUseTheForecastWhenThereIsOne` (WeatherTests.swift:643-673). */
    @Test
    fun `packing chips use the forecast when there is one`() {
        val warmAndWet = listOf(WeatherDay(date = "2026-11-20", condition = "Rain", highC = 24.0, lowC = 15.0, precipChance = 70))
        val override = PackingWeather.suggestions(ListType.PACKING, warmAndWet).orEmpty()
        val warm = PackingListGenerator.weatherItems(WeatherCategory.WARM).map { it.name }
        assertEquals(warm + listOf("Umbrella", "Waterproof Jacket"), override.map { it.name })
        assertTrue(override.all { it.subcategory == "For the Weather" && it.isSeasonal })
        // Mild already has an umbrella: it's listed once.
        val mild =
            PackingWeather
                .suggestions(
                    ListType.PACKING,
                    listOf(WeatherDay(date = "2026-11-20", condition = "Rain", highC = 14.0, lowC = 8.0, precipChance = 90)),
                ).orEmpty()
        assertEquals(1, mild.count { it.name == "Umbrella" })
        assertEquals("Waterproof Jacket", mild.last().name)
        // Only packing lists with weather.
        assertNull(PackingWeather.suggestions(ListType.GROCERY, warmAndWet))
        assertNull(PackingWeather.suggestions(ListType.PACKING, null))
        assertNull(PackingWeather.suggestions(ListType.PACKING, emptyList()))

        // The override replaces the month's seasonal chips and group.
        val chips = SuggestionBank.chips(ListType.PACKING, emptySet(), emptyList(), month = 11, seasonalOverride = override)
        assertEquals(override.map { it.name }, chips.take(override.size).map { it.name })
        assertEquals(override.map { it.name }, chips.filter { it.isSeasonal }.map { it.name })
        val without = SuggestionBank.chips(ListType.PACKING, emptySet(), emptyList(), month = 11, seasonalOverride = emptyList())
        assertTrue(without.none { it.isSeasonal })
        val sections = SuggestionBank.allItems(ListType.PACKING, month = 11, seasonalOverride = override)
        assertEquals("For the Weather", sections.first().subcategory)
        assertEquals(override.map { it.name }, sections.first().items.map { it.name })
        assertTrue(sections.none { it.subcategory == "Seasonal" })
        // Without one, nothing changes.
        assertEquals(
            SuggestionBank.allItems(ListType.PACKING, month = 11).map { it.subcategory },
            SuggestionBank.allItems(ListType.PACKING, month = 11, seasonalOverride = null).map { it.subcategory },
        )
        assertTrue(SuggestionBank.allItems(ListType.PACKING, month = 11).none { it.subcategory == "For the Weather" })
    }

    /** Port of iOS `WeatherTests.updatedLabelTodayAndEarlier` (M9b T7a). */
    @Test
    fun `updated label today and earlier`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val fetched = Instant.parse("2026-11-12T14:05:00Z")
        val sameDay = Instant.parse("2026-11-12T20:00:00Z")
        assertEquals("Updated 14:05", WeatherText.updated(fetched, sameDay, london, gb))
        assertEquals(", updated 14:05", WeatherText.updatedSpoken(fetched, sameDay, london, gb))
        // The day is the phone's: 14:05 in London is already the 12th evening in Tokyo, and "now" is the 13th there.
        assertEquals("Updated Thu 12 Nov", WeatherText.updated(fetched, sameDay, tokyo, gb))
        // Earlier days read as a date.
        val later = Instant.parse("2026-11-14T09:00:00Z")
        assertEquals("Updated Thu 12 Nov", WeatherText.updated(fetched, later, london, gb))
        assertEquals(", updated Thu 12 Nov", WeatherText.updatedSpoken(fetched, later, london, gb))
    }
}

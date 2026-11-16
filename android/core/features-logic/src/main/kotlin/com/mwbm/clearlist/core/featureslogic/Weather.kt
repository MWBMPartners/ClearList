package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.common.DateFormats
import com.mwbm.clearlist.core.common.LocalDay
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherCategory
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.model.WeatherHour
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * WeatherKit's 34 condition codes (REST PascalCase) → an SF Symbol name (multicolor on iPhone; Android draws the
 * symbol's Material glyph through `ClearlistIcons.forSymbol`), its night variant for hourly rows with `night: true`,
 * and a name. One table with iOS `WeatherConditions` (UtilitiesWeather.swift:12-71; M4 design §3.7), in its order.
 */
public object WeatherConditions {
    public data class Entry(
        val symbol: String,
        val nightSymbol: String?,
        val name: String,
    )

    public val table: Map<String, Entry> =
        linkedMapOf(
            "Clear" to Entry("sun.max.fill", "moon.stars.fill", "Clear"),
            "MostlyClear" to Entry("sun.max.fill", "cloud.moon.fill", "Mostly Clear"),
            "PartlyCloudy" to Entry("cloud.sun.fill", "cloud.moon.fill", "Partly Cloudy"),
            "MostlyCloudy" to Entry("cloud.fill", null, "Mostly Cloudy"),
            "Cloudy" to Entry("cloud.fill", null, "Cloudy"),
            "Foggy" to Entry("cloud.fog.fill", null, "Foggy"),
            "Haze" to Entry("sun.haze.fill", null, "Haze"),
            "Smoky" to Entry("smoke.fill", null, "Smoky"),
            "BlowingDust" to Entry("sun.dust.fill", null, "Blowing Dust"),
            "Breezy" to Entry("wind", null, "Breezy"),
            "Windy" to Entry("wind", null, "Windy"),
            "Drizzle" to Entry("cloud.drizzle.fill", null, "Drizzle"),
            "Rain" to Entry("cloud.rain.fill", null, "Rain"),
            "HeavyRain" to Entry("cloud.heavyrain.fill", null, "Heavy Rain"),
            "SunShowers" to Entry("cloud.sun.rain.fill", null, "Sun Showers"),
            "IsolatedThunderstorms" to Entry("cloud.sun.bolt.fill", null, "Isolated Thunderstorms"),
            "ScatteredThunderstorms" to Entry("cloud.bolt.fill", null, "Scattered Thunderstorms"),
            "Thunderstorms" to Entry("cloud.bolt.rain.fill", null, "Thunderstorms"),
            "StrongStorms" to Entry("cloud.bolt.rain.fill", null, "Strong Storms"),
            "Frigid" to Entry("thermometer.snowflake", null, "Frigid"),
            "Hot" to Entry("thermometer.sun.fill", null, "Hot"),
            "Hail" to Entry("cloud.hail.fill", null, "Hail"),
            "Flurries" to Entry("cloud.snow.fill", null, "Flurries"),
            "SunFlurries" to Entry("sun.snow.fill", null, "Sun Flurries"),
            "Snow" to Entry("cloud.snow.fill", null, "Snow"),
            "HeavySnow" to Entry("cloud.snow.fill", null, "Heavy Snow"),
            "Sleet" to Entry("cloud.sleet.fill", null, "Sleet"),
            "WintryMix" to Entry("cloud.sleet.fill", null, "Wintry Mix"),
            "FreezingDrizzle" to Entry("cloud.sleet.fill", null, "Freezing Drizzle"),
            "FreezingRain" to Entry("cloud.sleet.fill", null, "Freezing Rain"),
            "BlowingSnow" to Entry("wind.snow", null, "Blowing Snow"),
            "Blizzard" to Entry("wind.snow", null, "Blizzard"),
            "Hurricane" to Entry("hurricane", null, "Hurricane"),
            "TropicalStorm" to Entry("tropicalstorm", null, "Tropical Storm"),
        )

    /** Any code not in the table, including "Unknown" (iOS `changeable`). */
    public val changeable: Entry = Entry("cloud.sun.fill", null, "Changeable")

    /** The chance-of-rain glyph (iOS `rainSymbol`). */
    public const val RAIN_SYMBOL: String = "drop.fill"

    /** The code's symbol; at night, its night variant when it has one. */
    public fun symbol(
        code: String,
        night: Boolean = false,
    ): String {
        val entry = table[code] ?: changeable
        return if (night) entry.nightSymbol ?: entry.symbol else entry.symbol
    }

    /** The code's name, "Changeable" when unknown. */
    public fun name(code: String): String = (table[code] ?: changeable).name
}

/**
 * Whether the reader's locale reads weather in Fahrenheit: Settings ▸ Temperature's Automatic (iOS
 * `UnitTemperature(forLocale:usage: .weather)`, UtilitiesWeather.swift:105). The rule androidx `LocalePreferences`
 * applies, by hand so it runs the same on the JDK and ART: the locale's `mu` extension (Android 14's regional
 * preference adds it to the default locale) wins; otherwise CLDR's Fahrenheit regions. Kelvin counts as Celsius. Pass
 * `Locale.getDefault(Locale.Category.FORMAT)`.
 */
public object TemperaturePreference {
    /** CLDR's `unitPreferences` for weather temperature in Fahrenheit (as androidx's hard-coded list). */
    private val FAHRENHEIT_REGIONS = setOf("BS", "BZ", "KY", "PR", "PW", "US")

    public fun prefersFahrenheit(locale: Locale): Boolean {
        val unit = locale.getUnicodeLocaleType("mu").orEmpty()
        if (unit == "fahrenhe") return true
        if (unit == "celsius" || unit == "kelvin") return false
        return locale.country in FAHRENHEIT_REGIONS
    }
}

/** Degrees as the strip writes them (iOS `TemperatureText`, UtilitiesWeather.swift:110-138). */
public object TemperatureText {
    /**
     * "18°": the whole number, rounded half away from zero, in the reader's digits. Fahrenheit is `c × 9 / 5 + 32`. Not
     * a number (or absurdly large) gives "–°".
     */
    public fun degrees(
        celsius: Double,
        fahrenheit: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String {
        val value = if (fahrenheit) celsius * 9 / 5 + 32 else celsius
        if (!value.isFinite() || abs(value) >= 1_000_000) return "–°"
        val whole = (sign(value) * floor(abs(value) + 0.5)).toLong()
        return NumberFormat.getIntegerInstance(locale).format(whole) + "°"
    }
}

/**
 * The strip's and day sheet's dates and labels (iOS `WeatherText`, UtilitiesWeather.swift:140-211). Dates are the
 * place's local calendar dates ("yyyy-MM-dd"), so they read the same in any zone. The patterns are the locale's best
 * ones for iOS's `weekday(.wide).day().month(.wide)` and `weekday(.abbreviated).day()` (Android
 * `DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM")` and `"EEEd"`); the defaults are en_GB's.
 */
public object WeatherText {
    public const val LONG_DATE_PATTERN: String = "EEEE d MMMM"
    public const val SHORT_DAY_PATTERN: String = "EEE d"

    /**
     * A chip's accessibility label: "Saturday 21 November, Partly Cloudy, high 18°, low 11°", then ", 40% chance of
     * rain" from 10%, then ", typical for this time of year" on a typical day.
     */
    public fun dayLabel(
        day: WeatherDay,
        fahrenheit: Boolean,
        locale: Locale = Locale.getDefault(),
        longDatePattern: String = LONG_DATE_PATTERN,
    ): String {
        val parts =
            mutableListOf(
                longDate(day.date, locale, longDatePattern),
                WeatherConditions.name(day.condition),
                "high ${TemperatureText.degrees(day.highC, fahrenheit, locale)}",
                "low ${TemperatureText.degrees(day.lowC, fahrenheit, locale)}",
            )
        if (showsRain(day.precipChance)) parts += "${day.precipChance}% chance of rain"
        if (day.isTypical) parts += "typical for this time of year"
        return parts.joinToString(", ")
    }

    /**
     * When the forecast was fetched, for the strip's "Updated 14:05": the time when it was today in the phone's zone, else the date
     * ("Mon 9 Nov"; iOS `WeatherText.updatedWhen`).
     */
    public fun updatedWhen(
        fetchedAt: Instant,
        now: Instant,
        deviceZone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String {
        val fetchedDay = TripTime.localDate(fetchedAt, deviceZone)
        if (fetchedDay == TripTime.localDate(now, deviceZone)) return TripText.time(fetchedAt, deviceZone, locale)
        return TripText.headerDate(fetchedDay, locale)
    }

    /** "Updated 14:05" (today) or "Updated Mon 9 Nov" (earlier). */
    public fun updated(
        fetchedAt: Instant,
        now: Instant,
        deviceZone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String = "Updated " + updatedWhen(fetchedAt, now, deviceZone, locale)

    /** The strip's spoken tail: ", updated 14:05". */
    public fun updatedSpoken(
        fetchedAt: Instant,
        now: Instant,
        deviceZone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): String = ", updated " + updatedWhen(fetchedAt, now, deviceZone, locale)

    /** Rain chances under 10% aren't shown. */
    public fun showsRain(precipChance: Int): Boolean = precipChance >= 10

    /** "Saturday 21 November", in the reader's locale; the text itself when it isn't a date. */
    public fun longDate(
        day: String,
        locale: Locale = Locale.getDefault(),
        pattern: String = LONG_DATE_PATTERN,
    ): String = format(day, locale, pattern)

    /** "Sat 21", in the reader's locale. */
    public fun shortDay(
        day: String,
        locale: Locale = Locale.getDefault(),
        pattern: String = SHORT_DAY_PATTERN,
    ): String = format(day, locale, pattern)

    /** An hourly row's time ("08:00", or the locale's form) in the place's zone, on the device's 12/24-hour clock. */
    public fun hour(
        time: Instant,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = DueText.time(time, zone, locale, use24Hour)

    /** The hour in the place's zone as two ASCII digits, for the row's `weather-hour-<HH>` tag. */
    public fun hourId(
        time: Instant,
        zone: ZoneId,
    ): String =
        time
            .atZone(zone)
            .hour
            .toString()
            .padStart(2, '0')

    private fun format(
        day: String,
        locale: Locale,
        pattern: String,
    ): String {
        val date = LocalDay.parse(day) ?: return day
        return DateFormats.formatter(pattern, locale).format(date)
    }
}

/**
 * The day sheet's sentences, pure so tests pin them (iOS `WeatherSheetText`, ViewsWeatherStrip.swift:320-333). English,
 * like [WeatherText.dayLabel].
 */
public object WeatherSheetText {
    /** "High 18° · Low 11°". */
    public fun highLow(
        day: WeatherDay,
        fahrenheit: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String =
        "High ${TemperatureText.degrees(day.highC, fahrenheit, locale)} · Low ${TemperatureText.degrees(day.lowC, fahrenheit, locale)}"

    /** An hourly row read aloud: "14:00, Partly Cloudy, 15°, 40% chance of rain". */
    public fun hourLabel(
        hour: WeatherHour,
        zone: ZoneId,
        fahrenheit: Boolean,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val parts =
            mutableListOf(
                WeatherText.hour(hour.time, zone, locale, use24Hour),
                WeatherConditions.name(hour.condition),
                TemperatureText.degrees(hour.tempC, fahrenheit, locale),
            )
        if (WeatherText.showsRain(hour.precipChance)) parts += "${hour.precipChance}% chance of rain"
        return parts.joinToString(", ")
    }
}

/**
 * What the strip asks for (iOS `WeatherRequest`, ServicesWeatherService.swift:280-363): a place to about 1 km (2
 * decimals, rounded on the device as on the server, so no finer position leaves the phone), its zone, and the local
 * days, at most 31.
 */
public data class WeatherRequest(
    val latitude: Double,
    val longitude: Double,
    /** The place's IANA zone when it has a valid one; the server looks one up otherwise. */
    val timeZoneId: String?,
    /** The first and last local days, "yyyy-MM-dd". */
    val from: String,
    val to: String,
) {
    /** The zone the days are in: the place's, else the device's. */
    public val zone: ZoneId get() = EventPlace.zone(timeZoneId)

    /** The `days` body: `{"op":"days","lat","lng","from","to","lang","tz"?}`. */
    public fun body(language: String): JsonObject =
        buildJsonObject {
            put("op", "days")
            put("lat", latitude)
            put("lng", longitude)
            put("from", from)
            put("to", to)
            put("lang", language)
            timeZoneId?.let { put("tz", it) }
        }

    /** The `hours` body for one of the days. */
    public fun hoursBody(
        date: String,
        language: String,
    ): JsonObject =
        buildJsonObject {
            put("op", "hours")
            put("lat", latitude)
            put("lng", longitude)
            put("date", date)
            put("lang", language)
            timeZoneId?.let { put("tz", it) }
        }

    /** Memory and cache-file key: the rounded place, zone and range. */
    public val cacheKey: String get() = "$placeKey|$from|$to"

    /** One day's hours, whatever range asked for them. */
    public fun hoursKey(date: String): String = "$placeKey|hours|$date"

    private val placeKey: String get() = "$latitude,$longitude|${timeZoneId ?: "-"}"

    public companion object {
        /** The longest range one request covers (the server's limit). */
        public const val MAX_DAYS: Int = 31

        /** Trips starting further out show no weather. */
        public const val MAX_DAYS_AHEAD: Long = 365

        /**
         * The request for [place] from [start] to [end] (or the start's day alone): the local days in the place's zone,
         * those before today there dropped, at most 31. Null when no day remains (the trip is over) or when the first is
         * more than 365 days ahead (iOS `trip`, :324-343). [deviceZone] stands in for a zone the place lacks.
         */
        public fun trip(
            place: Place,
            start: Instant,
            end: Instant?,
            now: Instant = Instant.now(),
            deviceZone: ZoneId = ZoneId.systemDefault(),
        ): WeatherRequest? {
            val bounded = ServerBounds.place(place) ?: return null
            val zone = EventPlace.zone(bounded, deviceZone)
            val today = now.atZone(zone).toLocalDate()
            val startDay = start.atZone(zone).toLocalDate()
            val first = maxOf(today, startDay)
            val last = maxOf(end ?: start, start).atZone(zone).toLocalDate()
            val days = EventRange.localDays(first, last, MAX_DAYS)
            if (days.isEmpty() || ChronoUnit.DAYS.between(today, first) > MAX_DAYS_AHEAD) return null
            return WeatherRequest(rounded(bounded.latitude), rounded(bounded.longitude), bounded.timeZoneId, days.first(), days.last())
        }

        /** The list's weather: its effective place, from its start to its effective end (iOS `forList`, :345-349). */
        public fun forList(
            list: ClearList,
            now: Instant = Instant.now(),
            deviceZone: ZoneId = ZoneId.systemDefault(),
        ): WeatherRequest? {
            val place = EventPlace.effective(list) ?: return null
            val start = list.eventDate ?: return null
            return trip(place, start, EventRange.effectiveEnd(list), now, deviceZone)
        }

        /** [v] to 2 decimals (about 1.1 km), half away from zero, -0 becoming 0: the server's `round(v, 2)` (:351-355). */
        public fun rounded(v: Double): Double {
            val r = sign(v) * floor(abs(v) * 100 + 0.5) / 100
            return if (r == 0.0) 0.0 else r
        }

        /**
         * The reader's language for Apple's attribution, "en-GB" (iOS `language`, :357-362): the language subtag in its
         * modern form (Hebrew "he", not Java's "iw"), then the region when there is one; "en" without a language.
         */
        public fun language(locale: Locale = Locale.getDefault()): String {
            val language = locale.toLanguageTag().substringBefore('-').takeUnless { it.isEmpty() || it == "und" } ?: "en"
            val region = locale.country
            return if (region.isEmpty()) language else "$language-$region"
        }
    }
}

/** Whether the strip shows, and with which days (iOS `WeatherStripContent`, ServicesWeatherService.swift:365-376). */
public object WeatherStripContent {
    /**
     * The days the strip shows, or null to hide it: it needs a forecast, Apple's mark loaded, and at least one day from
     * [today] (the place's local date) on. A strip never shows without the attribution.
     */
    public fun days(
        forecast: WeatherForecast?,
        hasMark: Boolean,
        today: String,
    ): List<WeatherDay>? {
        if (forecast == null || !hasMark) return null
        return forecast.days.filter { it.date >= today }.ifEmpty { null }
    }
}

/**
 * Packing suggestions from the real forecast (iOS `PackingWeather`, ServicesPackingWeather.swift; M4 design §4.6): on
 * a packing list whose event has weather, the month's "Seasonal" chips give way to "For the Weather":
 * [PackingListGenerator]'s items for the forecast's category, plus rain gear when a day looks wet. Generated lists are
 * unchanged (a detected trip has no coordinates).
 */
public object PackingWeather {
    /** The chips' and More sheet's group for these suggestions (a data literal, like "Seasonal"). */
    public const val SUBCATEGORY: String = SuggestionBank.WEATHER_SUBCATEGORY

    /** Added when any day's chance of rain is 50% or more. */
    public val RAIN_ITEMS: List<String> = listOf("Umbrella", "Waterproof Jacket")

    /**
     * The category for the days' mean high, forecast and typical alike: from 30 °C tropical, from 20 warm, from 10 mild,
     * from 0 cold, else arctic. Null without days.
     */
    public fun category(days: List<WeatherDay>): WeatherCategory? {
        val highs = days.map { it.highC }.filter { it.isFinite() }
        if (highs.isEmpty()) return null
        val mean = highs.sum() / highs.size
        return when {
            mean >= 30 -> WeatherCategory.TROPICAL
            mean >= 20 -> WeatherCategory.WARM
            mean >= 10 -> WeatherCategory.MILD
            mean >= 0 -> WeatherCategory.COLD
            else -> WeatherCategory.ARCTIC
        }
    }

    /** Any day with a 50% chance of rain or more. */
    public fun isRainy(days: List<WeatherDay>): Boolean = days.any { it.precipChance >= 50 }

    /**
     * The seasonal override for a list's chips (`SuggestionBank.chips(seasonalOverride = …)`): null unless it's a packing
     * list with weather. Each item is in "For the Weather", seasonal, once (names compared lowercased).
     */
    public fun suggestions(
        listType: ListType,
        days: List<WeatherDay>?,
    ): List<SuggestionBankItem>? {
        if (listType != ListType.PACKING || days == null) return null
        val category = category(days) ?: return null
        val names = PackingListGenerator.weatherItems(category).map { it.name } + if (isRainy(days)) RAIN_ITEMS else emptyList()
        val seen = HashSet<String>()
        return names
            .filter { seen.add(it.lowercase(Locale.ROOT)) }
            .map { SuggestionBankItem.fromCatalog(it, SUBCATEGORY, isSeasonal = true) }
    }
}

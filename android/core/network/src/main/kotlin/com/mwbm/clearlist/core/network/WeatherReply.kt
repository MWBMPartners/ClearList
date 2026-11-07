package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalDay
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.floor

/** How one weather request ended (iOS `WeatherOutcome`, ServicesWeatherService.swift:146-158). */
public sealed interface WeatherOutcome {
    public data class Forecast(
        val forecast: WeatherForecast,
    ) : WeatherOutcome

    public data class Hours(
        val hours: List<WeatherHour>,
        val attribution: WeatherAttribution,
    ) : WeatherOutcome

    /** 503 (unconfigured, Apple paused, the product's budget spent): don't ask for this many seconds. */
    public data class Unavailable(
        val seconds: Double,
    ) : WeatherOutcome

    /** 429, the account's rate limit: wait this many seconds. */
    public data class RetryAfter(
        val seconds: Double,
    ) : WeatherOutcome

    /** Anything else (a bad reply, 4xx, 5xx). */
    public data object Failed : WeatherOutcome

    /** No answer at all. */
    public data object Offline : WeatherOutcome
}

/**
 * The weather function's replies read (status and body), leniently field by field and strictly for the attribution
 * (iOS `WeatherReplies` and the types' `validated()`, ServicesWeatherService.swift:77-278; API_CONTRACT §3.16). The JSON
 * of a forecast is also the cache file's ([json]), identical on iOS.
 */
public object WeatherReply {
    /** A 503's `retryAfter`, honoured as sent within 60 s…6 h; 6 h when it's missing (M4 design Addendum 3). */
    public const val UNAVAILABLE_MIN_SECONDS: Double = 60.0
    public const val UNAVAILABLE_MAX_SECONDS: Double = 21_600.0

    /** A 429's `retryAfter`: at least a minute, at most a day (the daily limit); a minute when missing. */
    public const val RATE_LIMIT_MIN_SECONDS: Double = 60.0
    public const val RATE_LIMIT_MAX_SECONDS: Double = 86_400.0

    /** A forecast's `expiresIn`, as the server sends it (60…10 800 s); 3 hours when missing. */
    public const val MINIMUM_EXPIRY: Int = 60
    public const val MAXIMUM_EXPIRY: Int = 10_800

    /** Temperatures outside this (°C) are not weather. */
    public val TEMPERATURE_RANGE: ClosedFloatingPointRange<Double> = -90.0..70.0

    /** Every attribution URL starts with this. */
    public const val APPLE_ORIGIN: String = "https://weatherkit.apple.com/"

    /** A `days` reply. */
    public fun days(response: HttpResponse): WeatherOutcome = days(response.status, response.body)

    public fun days(
        status: Int,
        body: String,
    ): WeatherOutcome {
        val json = parse(body)
        gate(status, json)?.let { return it }
        if (status != 200 || json == null) return WeatherOutcome.Failed
        return forecast(json)?.let(WeatherOutcome::Forecast) ?: WeatherOutcome.Failed
    }

    /** An `hours` reply. */
    public fun hours(response: HttpResponse): WeatherOutcome = hours(response.status, response.body)

    public fun hours(
        status: Int,
        body: String,
    ): WeatherOutcome {
        val json = parse(body)
        gate(status, json)?.let { return it }
        if (status != 200 || json == null) return WeatherOutcome.Failed
        val attribution = attribution(json["attribution"]) ?: return WeatherOutcome.Failed
        val rows = json["hours"] as? JsonArray ?: return WeatherOutcome.Failed
        return WeatherOutcome.Hours(rows.mapNotNull(::hour).sortedBy { it.time }, attribution)
    }

    /**
     * A forecast object (a 200 `days` reply, or a cache file's `forecast`) with every rule applied, or null without a
     * valid zone or Apple's attribution (iOS `forecast(reply:)`, :208-215).
     */
    public fun forecast(json: JsonObject): WeatherForecast? {
        val tz = json.string("tz") ?: return null
        val rows = json["days"] as? JsonArray ?: return null
        val attribution = attribution(json["attribution"]) ?: return null
        val expiresIn =
            number(json["expiresIn"])?.let { floor(it.coerceIn(MINIMUM_EXPIRY.toDouble(), MAXIMUM_EXPIRY.toDouble())).toInt() }
                ?: MAXIMUM_EXPIRY
        return validated(WeatherForecast(tz, rows.mapNotNull(::day), attribution, expiresIn))
    }

    /**
     * The forecast with every rule applied, or null without a valid zone or Apple's attribution: bad days dropped,
     * repeated dates keeping the first, sorted by date (iOS `WeatherForecast.validated`, :131-140).
     */
    public fun validated(forecast: WeatherForecast): WeatherForecast? {
        if (ServerBounds.timeZoneId(forecast.tz) == null) return null
        val attribution = validated(forecast.attribution) ?: return null
        val seen = HashSet<String>()
        val days =
            forecast.days
                .mapNotNull(::validated)
                .filter { seen.add(it.date) }
                .sortedBy { it.date }
        return WeatherForecast(forecast.tz, days, attribution, forecast.expiresIn.coerceIn(MINIMUM_EXPIRY, MAXIMUM_EXPIRY))
    }

    /**
     * The day with each rule applied, or null when it breaks one: a real "yyyy-MM-dd" date, finite temperatures in
     * −90…70 °C, a chance in 0…100. An odd condition code reads as "Unknown" (Changeable); `hours` only on forecast days,
     * `samples` (1…10) only on typical ones (iOS `WeatherDay.validated`, :77-89).
     */
    public fun validated(day: WeatherDay): WeatherDay? {
        if (LocalDay.parse(day.date) == null || !isTemperature(day.highC) || !isTemperature(day.lowC)) return null
        if (day.precipChance !in 0..100) return null
        return day.copy(
            condition = conditionCode(day.condition),
            hours = if (day.isTypical) null else day.hours,
            samples = if (day.isTypical) day.samples?.takeIf { it in 1..10 } else null,
        )
    }

    /**
     * The attribution when every URL is Apple's, else null: no attribution, no weather. The service name is trimmed
     * and cut to 100, "Apple Weather" when empty (iOS `WeatherAttribution.validated`, :113-120).
     */
    public fun validated(attribution: WeatherAttribution): WeatherAttribution? {
        if (!listOf(attribution.logoLight, attribution.logoDark, attribution.legalUrl).all(::isAppleUrl)) return null
        val name = SwiftText.trimmed(attribution.serviceName)
        return attribution.copy(
            serviceName = if (name.isEmpty()) WeatherAttribution.FALLBACK_SERVICE_NAME else ServerBounds.text(name, 100),
        )
    }

    /**
     * An https URL on weatherkit.apple.com: the prefix, at most 2048 bytes, printable ASCII without a backslash (iOS
     * `isAppleURL`, :246-251). The prefix ends in "/", so the host is Apple's; no URL parser is asked, so the JDK and
     * ART can't disagree.
     */
    public fun isAppleUrl(value: String): Boolean =
        value.startsWith(APPLE_ORIGIN) && value.length <= 2048 && value.all { it.code in 0x21..0x7E && it != '\\' }

    public fun isTemperature(value: Double): Boolean = value.isFinite() && value in TEMPERATURE_RANGE

    /** WeatherKit's codes are letters only (the server keeps `^[A-Za-z]{1,40}$`); anything else is "Unknown" (:257-263). */
    public fun conditionCode(value: String): String =
        value.takeIf { it.length in 1..40 && it.all { char -> char in 'A'..'Z' || char in 'a'..'z' } } ?: "Unknown"

    /**
     * The forecast as JSON: the reply's shape, which the cache file holds (`kind` "forecast" or "typical"; `hours` and
     * `samples` only when set; ServicesWeatherService.swift:65-75).
     */
    public fun json(forecast: WeatherForecast): JsonObject =
        buildJsonObject {
            put("tz", forecast.tz)
            put(
                "days",
                buildJsonArray {
                    for (day in forecast.days) {
                        add(
                            buildJsonObject {
                                put("date", day.date)
                                put("kind", if (day.isTypical) "typical" else "forecast")
                                put("condition", day.condition)
                                put("highC", day.highC)
                                put("lowC", day.lowC)
                                put("precipChance", day.precipChance)
                                day.hours?.let { put("hours", it) }
                                day.samples?.let { put("samples", it) }
                            },
                        )
                    }
                },
            )
            put(
                "attribution",
                buildJsonObject {
                    put("serviceName", forecast.attribution.serviceName)
                    put("logoLight", forecast.attribution.logoLight)
                    put("logoDark", forecast.attribution.logoDark)
                    put("legalURL", forecast.attribution.legalUrl)
                },
            )
            put("expiresIn", forecast.expiresIn)
        }

    // Reading

    /** 503 and 429 (any code), else null (iOS `gate(status:object:)`, :194-206). */
    private fun gate(
        status: Int,
        json: JsonObject?,
    ): WeatherOutcome? =
        when (status) {
            503 -> WeatherOutcome.Unavailable(retryAfter(json, UNAVAILABLE_MAX_SECONDS, UNAVAILABLE_MIN_SECONDS, UNAVAILABLE_MAX_SECONDS))
            429 -> WeatherOutcome.RetryAfter(retryAfter(json, RATE_LIMIT_MIN_SECONDS, RATE_LIMIT_MIN_SECONDS, RATE_LIMIT_MAX_SECONDS))
            else -> null
        }

    /** A reply's `retryAfter` (a JSON number), or [missing], within [min]…[max]. Shared with `PlacesReply`. */
    internal fun retryAfter(
        json: JsonObject?,
        missing: Double,
        min: Double,
        max: Double,
    ): Double = (number(json?.get("retryAfter")) ?: missing).coerceIn(min, max)

    private fun day(element: JsonElement): WeatherDay? {
        val json = element as? JsonObject ?: return null
        val date = json.string("date") ?: return null
        val kind = json.string("kind")?.takeIf { it == "forecast" || it == "typical" } ?: return null
        val high = number(json["highC"]) ?: return null
        val low = number(json["lowC"]) ?: return null
        val chance = percent(json["precipChance"]) ?: return null
        val typical = kind == "typical"
        return validated(
            WeatherDay(
                date = date,
                isTypical = typical,
                condition = json.string("condition") ?: "Unknown",
                highC = high,
                lowC = low,
                precipChance = chance,
                hours = if (typical) null else (json["hours"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                samples = if (typical) number(json["samples"])?.let(::exactInt) else null,
            ),
        )
    }

    private fun hour(element: JsonElement): WeatherHour? {
        val json = element as? JsonObject ?: return null
        val time = SupabaseTimestamp.parse(json.string("time")) ?: return null
        val temp = number(json["tempC"])?.takeIf(::isTemperature) ?: return null
        val chance = percent(json["precipChance"]) ?: return null
        val night = (json["night"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
        return WeatherHour(time, conditionCode(json.string("condition") ?: "Unknown"), temp, chance, night)
    }

    private fun attribution(element: JsonElement?): WeatherAttribution? {
        val json = element as? JsonObject ?: return null
        val light = json.string("logoLight") ?: return null
        val dark = json.string("logoDark") ?: return null
        val legal = json.string("legalURL") ?: return null
        return validated(WeatherAttribution(json.string("serviceName") ?: WeatherAttribution.FALLBACK_SERVICE_NAME, light, dark, legal))
    }

    internal fun parse(body: String): JsonObject? =
        try {
            SyncJson.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A finite JSON number (not a string, a boolean or null), as iOS reads an `NSNumber` that isn't a boolean. */
    internal fun number(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive.isString || primitive.booleanOrNull != null) return null
        return primitive.doubleOrNull?.takeIf { it.isFinite() }
    }

    /** A whole percentage in 0…100, rounded half away from zero (iOS `percent`, :273-277). */
    private fun percent(element: JsonElement?): Int? {
        val value = number(element)?.takeIf { it in 0.0..100.0 } ?: return null
        return floor(value + 0.5).toInt()
    }

    /** Swift's `Int(exactly:)`: a whole number in Int's range, else null. */
    private fun exactInt(value: Double): Int? =
        value.takeIf { it % 1.0 == 0.0 && it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt()
}

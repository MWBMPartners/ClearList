package com.mwbm.clearlist.core.model

import java.time.Instant

/**
 * One day of the weather strip: a forecast (the next 10 days) or a typical day (the same dates in past years). iOS
 * `WeatherDay` (ServicesWeatherService.swift:19-90). On the wire and in the cache file it's
 * `{"date","kind":"forecast"|"typical","condition","highC","lowC","precipChance","hours"?,"samples"?}` (`WeatherReply`).
 */
public data class WeatherDay(
    /** The place's local date, "yyyy-MM-dd". */
    val date: String,
    val isTypical: Boolean = false,
    /** WeatherKit's condition code (`WeatherConditions`). */
    val condition: String,
    val highC: Double,
    val lowC: Double,
    /** 0…100. */
    val precipChance: Int,
    /** Forecast days: whether the forecast has hours on this date. */
    val hours: Boolean? = null,
    /** Typical days: how many past years were averaged. */
    val samples: Int? = null,
)

/** One hour of a forecast day, for the day sheet (iOS `WeatherHour`, ServicesWeatherService.swift:92-101). */
public data class WeatherHour(
    val time: Instant,
    val condition: String,
    val tempC: Double,
    val precipChance: Int,
    val night: Boolean,
)

/**
 * Apple's attribution: the service name, the Weather mark for light and dark appearance, and the legal page ("Other data
 * sources"). Every URL is Apple's (iOS `WeatherAttribution`, ServicesWeatherService.swift:103-121).
 */
public data class WeatherAttribution(
    val serviceName: String,
    val logoLight: String,
    val logoDark: String,
    val legalUrl: String,
) {
    public companion object {
        public const val FALLBACK_SERVICE_NAME: String = "Apple Weather"
    }
}

/**
 * A `days` reply: the zone the dates are in, the days in date order, the attribution, and how many seconds it stays
 * fresh, 60…10 800 (iOS `WeatherForecast`, ServicesWeatherService.swift:123-144).
 */
public data class WeatherForecast(
    val tz: String,
    val days: List<WeatherDay>,
    val attribution: WeatherAttribution,
    val expiresIn: Int,
)

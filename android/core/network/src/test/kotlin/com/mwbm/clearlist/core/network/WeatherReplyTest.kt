package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * The weather function's replies (holiday plan M4, docs/plans/designs/M4-places-weather.md §4.3 and its Addendum;
 * supabase/functions/weather/handler.ts). Ports of iOS `WeatherTests` (ClearlistTests/WeatherTests.swift), under the
 * same names.
 */
class WeatherReplyTest {
    private val lightMark = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png"
    private val darkMark = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png"
    private val legal = "https://weatherkit.apple.com/legal-attribution.html"
    private val attributionJson =
        """"attribution":{"serviceName":"Apple Weather","logoLight":"$lightMark","logoDark":"$darkMark","legalURL":"$legal"}"""
    private val apple = WeatherAttribution("Apple Weather", lightMark, darkMark, legal)

    private fun day(
        date: String,
        condition: String = "PartlyCloudy",
        high: Double = 18.4,
        low: Double = 11.0,
        rain: Int = 20,
        kind: String = "forecast",
        extra: String = "",
    ) = """{"date":"$date","kind":"$kind","condition":"$condition","highC":$high,"lowC":$low,"precipChance":$rain$extra}"""

    private fun daysReply(
        days: List<String>,
        expiresIn: String = "10800",
        tz: String = "Europe/Madrid",
    ) = """{"tz":"$tz","days":[${days.joinToString(",")}],$attributionJson,"expiresIn":$expiresIn}"""

    /** Port of iOS `WeatherTests.weatherRepliesDecodeAndBadDaysAreDropped` (WeatherTests.swift:103-148). */
    @Test
    fun `weather replies decode and bad days are dropped`() {
        val json =
            daysReply(
                listOf(
                    day("2026-11-21", rain = 40, extra = ""","hours":true"""),
                    day(
                        "2026-12-02",
                        condition = "MostlyClear",
                        high = 15.9,
                        low = 8.1,
                        rain = 33,
                        kind = "typical",
                        extra = ""","samples":3""",
                    ),
                    day("2026-11-20", condition = "Not A Code!", extra = ""","samples":3"""),
                    day("2026-11-21", condition = "Rain"), // a repeated date keeps the first
                    day("2026-13-01"),
                    day("2026-02-30"),
                    day("21-11-2026"),
                    day("2026-11-22", kind = "hourly"),
                    day("2026-11-23", high = 200.0),
                    day("2026-11-24", low = -95.0),
                    day("2026-11-25", rain = 120),
                    day("2026-11-26", rain = -1),
                    """{"date":"2026-11-27","kind":"forecast","condition":"Clear","highC":"18","lowC":11,"precipChance":0}""",
                    """{"date":"2026-11-28","kind":"forecast","condition":"Clear","lowC":11,"precipChance":0}""",
                    """{"date":"2026-11-29","kind":"forecast","condition":"Clear","highC":true,"lowC":11,"precipChance":0}""",
                ),
                expiresIn = "99999",
            )
        val forecast = assertIs<WeatherOutcome.Forecast>(WeatherReply.days(200, json)).forecast
        assertEquals("Europe/Madrid", forecast.tz)
        assertEquals(listOf("2026-11-20", "2026-11-21", "2026-12-02"), forecast.days.map { it.date })
        assertEquals("Unknown", forecast.days[0].condition)
        assertEquals(null, forecast.days[0].samples) // only typical days have samples
        assertEquals(
            WeatherDay(date = "2026-11-21", condition = "PartlyCloudy", highC = 18.4, lowC = 11.0, precipChance = 40, hours = true),
            forecast.days[1],
        )
        assertEquals(
            WeatherDay(
                date = "2026-12-02",
                isTypical = true,
                condition = "MostlyClear",
                highC = 15.9,
                lowC = 8.1,
                precipChance = 33,
                samples = 3,
            ),
            forecast.days[2],
        )
        assertEquals(10_800, forecast.expiresIn)
        assertEquals(apple, forecast.attribution)

        // expiresIn is kept within 60…10 800, and assumed 3 hours when missing.
        fun expiry(value: String) =
            (WeatherReply.days(200, daysReply(emptyList(), expiresIn = value)) as? WeatherOutcome.Forecast)?.forecast?.expiresIn
        assertEquals(60, expiry("5"))
        assertEquals(4000, expiry("4000"))
        assertEquals(10_800, expiry("null"))
        assertEquals(10_800, expiry("1e300"))
        // An empty answer is a forecast with no days (the strip hides); a bad zone or shape fails.
        assertNotEquals(WeatherOutcome.Failed, WeatherReply.days(200, daysReply(emptyList())))
        assertEquals(WeatherOutcome.Failed, WeatherReply.days(200, daysReply(emptyList(), tz = "../etc")))
        assertEquals(WeatherOutcome.Failed, WeatherReply.days(200, "[]"))
        assertEquals(WeatherOutcome.Failed, WeatherReply.days(200, "not json"))
        for (status in listOf(400, 401, 403, 413, 422, 500, 502, 504)) {
            assertEquals(WeatherOutcome.Failed, WeatherReply.days(status, daysReply(listOf(day("2026-11-21")))), "$status")
        }
        // The forecast's JSON is the reply's, so the cache file reads back the same.
        val written = WeatherReply.json(forecast).toString()
        assertEquals(forecast, (WeatherReply.days(200, written) as WeatherOutcome.Forecast).forecast)
    }

    /** Port of iOS `WeatherTests.repliesWithoutApplesAttributionAreRefused` (WeatherTests.swift:150-172). */
    @Test
    fun `replies without Apple's attribution are refused`() {
        val good = daysReply(listOf(day("2026-11-21")))
        val cases =
            listOf(
                good.replace(lightMark, "https://evil.test/assets/branding/x.png"),
                good.replace(darkMark, "http://weatherkit.apple.com/assets/branding/x.png"),
                good.replace(legal, "https://weatherkit.apple.com.evil.test/legal"),
                good.replace(legal, "https://weatherkit.apple.com/legal attribution"),
                good.replace(attributionJson, """"attribution":null"""),
                good.replace(""","logoDark":"$darkMark"""", ""),
            )
        for (json in cases) assertEquals(WeatherOutcome.Failed, WeatherReply.days(200, json), json)
        // The service name falls back; the URLs are what must be Apple's.
        val unnamed = good.replace(""""serviceName":"Apple Weather",""", "")
        assertEquals("Apple Weather", assertIs<WeatherOutcome.Forecast>(WeatherReply.days(200, unnamed)).forecast.attribution.serviceName)
        // Hours need it too.
        val hours =
            """{"tz":"Europe/Madrid","date":"2026-11-21","hours":[],""" +
                """"attribution":{"serviceName":"x","logoLight":"https://a.test/1.png",""" +
                """"logoDark":"$darkMark","legalURL":"$legal"}}"""
        assertEquals(WeatherOutcome.Failed, WeatherReply.hours(200, hours))
    }

    /** Port of iOS `WeatherTests.anUnavailableRetryAfterIsHonouredWithinAMinuteAndSixHours` (WeatherTests.swift:174-190). */
    @Test
    fun `an unavailable retry after is honoured within a minute and six hours`() {
        fun unavailable(body: String) = WeatherReply.days(503, body)
        assertEquals(WeatherOutcome.Unavailable(120.0), unavailable("""{"code":"weather_unavailable","retryAfter":120}"""))
        assertEquals(WeatherOutcome.Unavailable(21_600.0), unavailable("""{"code":"weather_unconfigured","retryAfter":21600}"""))
        assertEquals(WeatherOutcome.Unavailable(600.0), unavailable("""{"code":"weather_unconfigured","retryAfter":600}"""))
        assertEquals(WeatherOutcome.Unavailable(60.0), unavailable("""{"retryAfter":5}"""))
        assertEquals(WeatherOutcome.Unavailable(21_600.0), unavailable("""{"retryAfter":999999}"""))
        assertEquals(WeatherOutcome.Unavailable(21_600.0), unavailable("""{"retryAfter":"soon"}"""))
        assertEquals(WeatherOutcome.Unavailable(21_600.0), unavailable(""))
        assertEquals(WeatherOutcome.Unavailable(90.0), WeatherReply.hours(503, """{"retryAfter":90}"""))
        // 429 is the account's limit: at least a minute.
        assertEquals(WeatherOutcome.RetryAfter(600.0), WeatherReply.days(429, """{"code":"rate_limited","retryAfter":600}"""))
        assertEquals(WeatherOutcome.RetryAfter(60.0), WeatherReply.days(429, """{"retryAfter":5}"""))
        assertEquals(WeatherOutcome.RetryAfter(60.0), WeatherReply.days(429, ""))
    }
}

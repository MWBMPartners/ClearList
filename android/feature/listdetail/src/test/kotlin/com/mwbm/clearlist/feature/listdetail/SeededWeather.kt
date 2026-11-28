package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.imageio.ImageIO

/**
 * The canned places and weather of iOS's UI tests (UtilitiesUITestSeeds.swift: `UITestPlaceSeed`, `UITestWeatherSeed` and
 * the gallery's London trip, UtilitiesStyleGallery.swift `applyWeatherTrip`), as fakes behind the real [PlaceSearch] and
 * [WeatherStore]: the `places` and `weather` functions answer from here, so nothing reaches a server. Same data: London,
 * the trip starting 2 days out and lasting 16 days, 8 forecast days and then 8 typical ones with 3 samples, hours 06-22
 * with night from 19.
 */
internal object SeededWeather {
    /** The zone of the gallery's London trip. */
    const val ZONE = "Europe/London"

    /** Forecast days from today; later days are "typical" (iOS `forecastDays`). */
    private const val FORECAST_DAYS = 10

    private const val LIGHT = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_light.png"
    private const val DARK = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_dark.png"
    private const val LEGAL = "https://weatherkit.apple.com/legal-attribution.html"
    private const val ATTRIBUTION =
        """"attribution":{"serviceName":"Apple Weather","logoLight":"$LIGHT","logoDark":"$DARK","legalURL":"$LEGAL"}"""
    private val conditions = listOf("Clear", "PartlyCloudy", "Rain", "Cloudy", "SunShowers")

    /** The gallery list's London trip: from 2 days out, for 16 days, a packing list in the loml colour. */
    val london = Place("London", "England, United Kingdom", 51.5074, -0.1278, null, ZONE)

    fun trip(now: Instant = Gallery.NOW): ClearList {
        val start = now.plusSeconds(2 * 86_400)
        return Gallery.loml.copy(
            listType = ListType.PACKING,
            eventDate = start,
            eventEndDate = start.plusSeconds(15 * 86_400),
            eventPlace = london.name,
            place = london,
        )
    }

    /** A stand-in for Apple's mark: a grey rectangle, 112 by 28 (iOS `markPNG`). */
    fun markPng(): ByteArray {
        val image = BufferedImage(112, 28, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 112) for (y in 0 until 28) image.setRGB(x, y, 0xFF595966.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    /** The store the seed gives the app: `forecast` answers a made-up forecast, `unconfigured` a 503, as iOS's launch argument. */
    fun store(
        unconfigured: Boolean = false,
        now: Instant = Gallery.NOW,
        withMark: Boolean = true,
    ): WeatherStore =
        WeatherStore(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            fetch = { body ->
                if (unconfigured) {
                    HttpResponse(503, """{"code":"weather_unconfigured","retryAfter":21600}""")
                } else {
                    HttpResponse(200, reply(body, now))
                }
            },
            isSignedIn = { true },
            gate = ServiceGate(InMemoryPreferenceStore(), WeatherStore.GATE_KEY) { now },
            cache = null,
            markFetch = { if (withMark) markPng() else null },
            clock = { now },
            language = { "en-GB" },
            io = Dispatchers.Unconfined,
        )

    /** The strip's inputs for [list], with the forecast and Apple's mark loaded (both appearances) from [store]. */
    fun ui(
        store: WeatherStore,
        list: ClearList = trip(),
        fahrenheit: Boolean = false,
        now: Instant = Gallery.NOW,
    ): WeatherUi {
        val request = checkNotNull(WeatherRequest.forList(list, now, ZoneId.of(ZONE)))
        runBlocking {
            store.load(request)
            store.forecast(request)?.attribution?.let {
                store.loadMark(it, dark = false)
                store.loadMark(it, dark = true)
            }
        }
        val forecast = store.forecast(request)
        val attribution = forecast?.attribution
        return WeatherUi(
            request,
            list.place?.name.orEmpty(),
            forecast,
            store.today(request),
            attribution?.let { store.mark(it, dark = false) },
            attribution?.let { store.mark(it, dark = true) },
            fahrenheit,
        )
    }

    private fun reply(
        body: JsonObject,
        now: Instant,
    ): String {
        if (body.getValue("op").jsonPrimitive.content ==
            "hours"
        ) {
            return """{"hours":[${hours(body.getValue("date").jsonPrimitive.content)}],$ATTRIBUTION}"""
        }
        val from = LocalDate.parse(body.getValue("from").jsonPrimitive.content)
        val to = LocalDate.parse(body.getValue("to").jsonPrimitive.content)
        val today = now.atZone(ZoneId.of(ZONE)).toLocalDate()
        val days =
            generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.take(WeatherRequest.MAX_DAYS).map { day ->
                val ahead = ChronoUnit.DAYS.between(today, day).toInt()
                val typical = ahead >= FORECAST_DAYS
                val extra = if (typical) """"samples":3""" else """"hours":true"""
                """{"date":"$day","kind":"${if (typical) "typical" else "forecast"}","condition":"${conditions[Math.abs(ahead) % 5]}",""" +
                    """"highC":${14 + Math.abs(ahead) % 5},"lowC":8,"precipChance":${Math.abs(ahead) % 4 * 20},$extra}"""
            }
        return """{"tz":"$ZONE","days":[${days.joinToString(",")}],$ATTRIBUTION,"expiresIn":10800}"""
    }

    private fun hours(date: String): String {
        val zone = ZoneId.of(ZONE)
        return (6..22).joinToString(",") { hour ->
            val time =
                LocalDate
                    .parse(date)
                    .atTime(hour, 0)
                    .atZone(zone)
                    .toInstant()
            """{"time":"$time","condition":"${if (hour >= 19) "Clear" else "PartlyCloudy"}","tempC":${10 + hour % 7},""" +
                """"precipChance":${if (hour % 3 == 0) 40 else 0},"night":${hour >= 19}}"""
        }
    }

    /** The canned place search (iOS `UITestPlaceSeed`): two suggestions, found by a case-insensitive fragment of their title. */
    fun places(scope: CoroutineScope): PlaceSearch =
        PlaceSearch(
            scope,
            { body ->
                when (body.getValue("op").jsonPrimitive.content) {
                    "autocomplete" -> {
                        val q = body.getValue("q").jsonPrimitive.content
                        val found = seededPlaces.filter { it.first.contains(q, ignoreCase = true) }
                        HttpResponse(200, """{"results":[${found.joinToString(",") { suggestion(it) }}]}""")
                    }
                    else -> HttpResponse(200, """{"results":[]}""")
                }
            },
            { true },
            ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) { Instant.EPOCH },
        )

    val sagrada =
        Place("Sagrada Família", "Carrer de Mallorca, 401, Barcelona, Spain", 41.403629, 2.174356, "I63802885C0D1C4CF", "Europe/Madrid")
    val sagradaMetro = Place("Sagrada Família Metro", "Barcelona, Spain", 41.404, 2.175, null, "Europe/Madrid")
    private val seededPlaces = listOf(sagrada.name to sagrada, sagradaMetro.name to sagradaMetro)

    private fun suggestion(row: Pair<String, Place>): String {
        val place = row.second
        return """{"title":"${place.name}","subtitle":"${place.address}","completion":"/${place.name}","place":{"name":"${place.name}",""" +
            """"address":"${place.address}","lat":${place.latitude},"lng":${place.longitude},"tz":"${place.timeZoneId}"}}"""
    }

    /** How many days the trip's request covers (16). */
    fun days(list: ClearList = trip()): Int = EventRange.days(list.eventDate!!, EventRange.effectiveEnd(list), ZoneId.of(ZONE)).size
}

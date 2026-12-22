package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// The Day map's rules (holiday plan M9a §3.2, docs/plans/designs/M9a-now-next-map-optimise.md; iOS UtilitiesDayMap.swift): which plans
// are pins and their numbers, the mode of the leg into each pin, the next stop, the card's caption, and the map links; then Android's
// own, the GeoJSON MapLibre draws and the Web Mercator fit the offline schematic draws. Pure: plans in, values out. Times are whole
// seconds since 1970. The shared vectors are DayMapVectors.json (ios/ClearlistTests, DayMapTest). Every number printed here uses
// Locale.ROOT, so a device's language never changes a link or a coordinate.

/** A plan reduced to what the map reads (iOS `DayMapPlan`). Callers pass a day's plans in [DayOrder]. */
public data class DayMapPlan(
    val id: String,
    val name: String,
    val point: TravelPoint?,
    val start: Long?,
    val checked: Boolean,
    val crossedOut: Boolean,
    val travelModeToNext: String?,
)

/** A numbered stop on the map (iOS `DayMapPin`). [modeIn] is how you get to it. */
public data class DayMapPin(
    val id: String,
    val number: Int,
    val name: String,
    val point: TravelPoint,
    val start: Long?,
    val checked: Boolean,
    val modeIn: TravelMode,
    /** A place to stay, drawn as a bed (Where to stay's map). */
    val stay: Boolean = false,
)

/** What the selected pin's card says first: "Next plan" or "Plan n of total" (resolved to words in the screen). */
public sealed interface DayMapCaption {
    public data object NextStop : DayMapCaption

    public data class StopOf(
        val number: Int,
        val total: Int,
    ) : DayMapCaption
}

/** iOS `DayMap` (UtilitiesDayMap.swift:37-). */
public object DayMap {
    /**
     * The day's placed, not crossed-out plans in the order given, numbered from 1. `modeIn` is the previous pin's `travelModeToNext`
     * (else [defaultMode]); the first pin's is [defaultMode]. A crossed-out or unplaced plan between two pins hands over nothing.
     */
    public fun pins(
        plans: List<DayMapPlan>,
        defaultMode: TravelMode,
    ): List<DayMapPin> {
        val pins = mutableListOf<DayMapPin>()
        var mode = defaultMode
        for (plan in plans) {
            if (plan.crossedOut) continue
            val point = plan.point ?: continue
            pins += DayMapPin(plan.id, pins.size + 1, plan.name, point, plan.start, plan.checked, mode)
            mode = TravelMode.effective(plan.travelModeToNext, defaultMode)
        }
        return pins
    }

    /** Plans that aren't crossed out and have no place. */
    public fun unplacedCount(plans: List<DayMapPlan>): Int = plans.count { !it.crossedOut && it.point == null }

    /** The Map button shows when there is at least one pin. */
    public fun isAvailable(plans: List<DayMapPlan>): Boolean = plans.any { !it.crossedOut && it.point != null }

    /**
     * The next stop: on today (in the stop's zone), the first unchecked pin after the last pin whose start is at or before [now], else
     * the first unchecked pin, else the first pin. On another day: the first unchecked pin, else the first pin. Null for no pins.
     */
    public fun nextStop(
        pins: List<DayMapPin>,
        isToday: Boolean,
        now: Long,
    ): String? {
        var after = 0
        if (isToday) {
            val last = pins.indexOfLast { (it.start ?: Long.MAX_VALUE) <= now }
            if (last >= 0) after = last + 1
        }
        val found = pins.drop(after).firstOrNull { !it.checked } ?: pins.firstOrNull { !it.checked } ?: pins.firstOrNull()
        return found?.id
    }

    /** "Next plan" (today and this is the next stop) or "Plan n of total": the pins are the day's plans, not the trip's stops. */
    public fun caption(
        pin: DayMapPin,
        pins: List<DayMapPin>,
        isToday: Boolean,
        now: Long,
    ): DayMapCaption =
        if (isToday &&
            nextStop(pins, isToday = true, now = now) == pin.id
        ) {
            DayMapCaption.NextStop
        } else {
            DayMapCaption.StopOf(pin.number, pins.size)
        }

    private fun coordinates(point: TravelPoint): String = String.format(Locale.ROOT, "%.6f,%.6f", point.lat, point.lng)

    /** From the current location (no saddr): `https://maps.apple.com/?daddr=<lat>,<lng>&dirflg=<w|d|r>`, 6 decimals. */
    public fun appleMaps(
        to: TravelPoint,
        mode: TravelMode,
    ): String =
        "https://maps.apple.com/?daddr=${coordinates(to)}&dirflg=${
            when (mode) {
                TravelMode.WALK -> "w"
                TravelMode.DRIVE -> "d"
                TravelMode.TRANSIT -> "r"
            }
        }"

    /** `https://www.google.com/maps/dir/?api=1&destination=<lat>,<lng>&travelmode=<walking|driving|transit>`: the app's "Open in Maps". */
    public fun googleMaps(
        to: TravelPoint,
        mode: TravelMode,
    ): String =
        "https://www.google.com/maps/dir/?api=1&destination=${coordinates(to)}&travelmode=${
            when (mode) {
                TravelMode.WALK -> "walking"
                TravelMode.DRIVE -> "driving"
                TravelMode.TRANSIT -> "transit"
            }
        }"
}

/**
 * The map sheet's sizes (iOS `ViewsDayMapSheet.swift:110`): the map takes 45% of the sheet, at most [MAX_MAP_HEIGHT]; at an accessibility
 * text size the card stacks its button under the text and the map shrinks to 35%.
 */
public object DayMapLayout {
    public const val MAX_MAP_HEIGHT: Float = 360f
    public const val MAP_SHARE: Float = 0.45f
    public const val MAP_SHARE_ACCESSIBLE: Float = 0.35f

    /** The font scale from which the card stacks (Android's stand-in for iOS's accessibility sizes; the bills screens use it too). */
    public const val ACCESSIBILITY_FONT_SCALE: Float = 1.5f

    /** The map's height in dp for a sheet [sheetHeight] dp tall. */
    public fun mapHeight(
        sheetHeight: Float,
        accessible: Boolean,
    ): Float = min(MAX_MAP_HEIGHT, sheetHeight * if (accessible) MAP_SHARE_ACCESSIBLE else MAP_SHARE)

    public fun isAccessible(fontScale: Float): Boolean = fontScale >= ACCESSIBILITY_FONT_SCALE
}

/** Where the map's tiles come from and how MapLibre is set (§3.1): one place to change if the owner prefers another source. */
public object DayMapStyle {
    /** OpenFreeMap's "liberty" style: keyless OpenStreetMap vector tiles, light in both themes. */
    public const val URL: String = "https://tiles.openfreemap.org/styles/liberty"

    /** The attribution OpenFreeMap asks for, always visible over the map. */
    public const val ATTRIBUTION: String = "OpenFreeMap © OpenMapTiles © OpenStreetMap contributors"

    /** What tapping the attribution opens. */
    public const val COPYRIGHT_URL: String = "https://www.openstreetmap.org/copyright"

    public const val MIN_ZOOM: Double = 3.0
    public const val MAX_ZOOM: Double = 18.0

    /** The zoom a lone pin, or a tapped row, is shown at (about the 1200 m window iOS uses). */
    public const val STOP_ZOOM: Double = 15.0

    /** MapLibre's ambient tile cache, set once (no offline regions, no prefetch). */
    public const val CACHE_BYTES: Long = 32L * 1024 * 1024
}

/** The GeoJSON MapLibre's two sources hold (§3.4): coordinates are `[lng, lat]` numbers, 6 decimals. */
public object DayMapGeoJson {
    private const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

    private fun number(value: Double): String = String.format(Locale.ROOT, "%.6f", value)

    /** A FeatureCollection of Points, one per pin, with properties `id`, `number`, `selected`, `checked` and, for a bed, `stay`. */
    public fun pins(
        pins: List<DayMapPin>,
        selected: String?,
    ): String {
        val features =
            pins.joinToString(",") { pin ->
                """{"type":"Feature","properties":{"id":${JsonPrimitive(pin.id)},"number":${pin.number},""" +
                    """"selected":${pin.id == selected},"checked":${pin.checked}${if (pin.stay) ",\"stay\":true" else ""}},""" +
                    """"geometry":{"type":"Point","coordinates":[${number(pin.point.lng)},${number(pin.point.lat)}]}}"""
            }
        return """{"type":"FeatureCollection","features":[$features]}"""
    }

    /** A LineString through the pins in order, or an empty collection under two pins. */
    public fun route(pins: List<DayMapPin>): String {
        if (pins.size < 2) return EMPTY
        val line = pins.joinToString(",") { "[${number(it.point.lng)},${number(it.point.lat)}]" }
        return """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},""" +
            """"geometry":{"type":"LineString","coordinates":[$line]}}]}"""
    }
}

/** A point in the world's pixels, or on the screen. */
public data class MapPoint(
    val x: Double,
    val y: Double,
)

/** Web Mercator, as the tiles are drawn (§3.2). */
public object WebMercator {
    /** The latitude Web Mercator stops at. */
    public const val MAX_LATITUDE: Double = 85.05113

    internal const val WORLD_PX: Double = 256.0

    /** [lat], [lng] in pixels on a 256 px world at zoom 0: x grows east, y grows south. */
    public fun worldPx(
        lat: Double,
        lng: Double,
    ): MapPoint {
        val phi = Math.toRadians(lat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
        val x = (lng + 180.0) / 360.0 * WORLD_PX
        val y = (0.5 - ln((1 + sin(phi)) / (1 - sin(phi))) / (4 * PI)) * WORLD_PX
        return MapPoint(x, y)
    }
}

/** How the schematic draws pins: a screen point is `world * scale + offset`. */
public data class SchematicFit(
    val scale: Double,
    val offsetX: Double,
    val offsetY: Double,
) {
    /** Where [point] lands in the box. */
    public fun project(point: TravelPoint): MapPoint {
        val world = WebMercator.worldPx(point.lat, point.lng)
        return MapPoint(world.x * scale + offsetX, world.y * scale + offsetY)
    }

    public companion object {
        /** A box narrower than this (degrees) is widened to it, so one pin sits centred and two very close ones don't zoom in without end. */
        public const val MIN_SPAN: Double = 0.002

        /**
         * The scale and offset that centre the pins' bounding box in a [widthPx] x [heightPx] box and fit it inside [paddingPx] of each
         * edge, the larger span filling its side. A span under [MIN_SPAN] degrees counts as [MIN_SPAN].
         */
        public fun fit(
            points: List<TravelPoint>,
            widthPx: Double,
            heightPx: Double,
            paddingPx: Double,
        ): SchematicFit {
            if (points.isEmpty()) return SchematicFit(1.0, 0.0, 0.0)
            val world = points.map { WebMercator.worldPx(it.lat, it.lng) }
            // Widened to the least span in pixels (MIN_SPAN degrees of longitude), about the box's own centre.
            val least = MIN_SPAN / 360.0 * WebMercator.WORLD_PX
            val dx = max(world.maxOf { it.x } - world.minOf { it.x }, least)
            val dy = max(world.maxOf { it.y } - world.minOf { it.y }, least)
            val availableX = max(widthPx - 2 * paddingPx, 1.0)
            val availableY = max(heightPx - 2 * paddingPx, 1.0)
            val scale = min(availableX / dx, availableY / dy)
            val centre = MapPoint((world.maxOf { it.x } + world.minOf { it.x }) / 2, (world.maxOf { it.y } + world.minOf { it.y }) / 2)
            return SchematicFit(scale, widthPx / 2 - centre.x * scale, heightPx / 2 - centre.y * scale)
        }
    }
}

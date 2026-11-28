package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Day map's rules (holiday plan M9a §3.2, §5.2; iOS `DayMapTests`, same names) on the shared vectors in DayMapVectors.json
 * ([DayMapVectors.JSON]), then Android's own: the GeoJSON MapLibre draws and the Web Mercator fit the schematic draws.
 */
private object DayMapVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(DayMapVectors.JSON).jsonObject }

    val defaultMode: TravelMode by lazy { checkNotNull(TravelMode.fromRaw(root.getValue("defaultMode").jsonPrimitive.content)) }

    fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }

    val plans: List<DayMapPlan> by lazy {
        rows("plans").map { row ->
            val lat = row["lat"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.double
            val lng = row["lng"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.double
            DayMapPlan(
                id = row.text("id"),
                name = row.text("name"),
                point = if (lat != null && lng != null) TravelPoint(lat, lng) else null,
                start = row["start"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long,
                checked = row.getValue("checked").jsonPrimitive.boolean,
                crossedOut = row.getValue("crossedOut").jsonPrimitive.boolean,
                travelModeToNext = row["travelModeToNext"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
            )
        }
    }

    val pins: List<DayMapPin> get() = DayMap.pins(plans, defaultMode)

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
}

private val HERE = TravelPoint(51.5, -0.1)

private fun plan(
    id: String,
    at: TravelPoint? = HERE,
    crossedOut: Boolean = false,
    mode: String? = null,
    start: Long? = null,
    checked: Boolean = false,
): DayMapPlan = DayMapPlan(id, "Plan $id", at, start, checked, crossedOut, mode)

class DayMapTest {
    @Test
    fun `pins follow the vectors`() {
        val expected = DayMapVectorFile.rows("pins")
        val pins = DayMapVectorFile.pins
        assertEquals(expected.map { it.getValue("id").jsonPrimitive.content }, pins.map { it.id })
        assertEquals(expected.map { it.getValue("number").jsonPrimitive.int }, pins.map { it.number })
        assertEquals(expected.map { it.getValue("modeIn").jsonPrimitive.content }, pins.map { it.modeIn.raw })
        // The names the sheet shows come along.
        assertEquals(listOf("Plan A", "Plan B", "Plan C", "Plan E", "Plan F"), pins.map { it.name })
    }

    @Test
    fun `pins keep only placed plans that are not crossed out and number from one`() {
        val pins = DayMap.pins(listOf(plan("x", at = null), plan("a", crossedOut = true), plan("b"), plan("c")), TravelMode.DRIVE)
        assertEquals(listOf("b", "c"), pins.map { it.id })
        assertEquals(listOf(1, 2), pins.map { it.number })
        assertTrue(DayMap.pins(emptyList(), TravelMode.WALK).isEmpty())
    }

    @Test
    fun `pins keep the order they are given`() {
        // The caller passes DayOrder; a later id or a smaller start never moves a pin.
        val pins = DayMap.pins(listOf(plan("z", start = 900), plan("a", start = 100), plan("m")), TravelMode.WALK)
        assertEquals(listOf("z", "a", "m"), pins.map { it.id })
    }

    @Test
    fun `each pin takes the mode of the pin before it`() {
        // A crossed-out or unplaced plan between two pins doesn't hand over its mode; the pin before does.
        val pins =
            DayMap.pins(
                listOf(
                    plan("a", mode = "transit"),
                    plan("gone", crossedOut = true, mode = "drive"),
                    plan("none", at = null, mode = "drive"),
                    plan("b", mode = "bogus"),
                    plan("c"),
                ),
                TravelMode.DRIVE,
            )
        assertEquals(listOf(TravelMode.DRIVE, TravelMode.TRANSIT, TravelMode.DRIVE), pins.map { it.modeIn })
    }

    @Test
    fun `unplaced count ignores crossed out`() {
        assertEquals(
            DayMapVectorFile.root
                .getValue("unplacedCount")
                .jsonPrimitive.int,
            DayMap.unplacedCount(DayMapVectorFile.plans),
        )
        assertEquals(1, DayMap.unplacedCount(listOf(plan("x", at = null), plan("y", at = null, crossedOut = true), plan("z"))))
        assertEquals(0, DayMap.unplacedCount(emptyList()))
    }

    @Test
    fun `next stop follows the vectors`() {
        for (row in DayMapVectorFile.rows("nextStop")) {
            var pins = DayMapVectorFile.pins
            if (row["allChecked"]?.jsonPrimitive?.boolean == true) pins = pins.map { it.copy(checked = true) }
            val result = DayMap.nextStop(pins, row.getValue("isToday").jsonPrimitive.boolean, row.getValue("now").jsonPrimitive.long)
            assertEquals(row.getValue("result").jsonPrimitive.content, result, row.getValue("case").jsonPrimitive.content)
        }
        assertNull(DayMap.nextStop(emptyList(), isToday = true, now = 0))
    }

    @Test
    fun `next stop on today starts after the last started pin and skips done ones`() {
        val pins =
            DayMap.pins(
                listOf(plan("a", start = 100), plan("b", start = 200, checked = true), plan("c"), plan("d", start = 300)),
                TravelMode.WALK,
            )
        assertEquals("c", DayMap.nextStop(pins, isToday = true, now = 100), "Started at now counts as started; b is done")
        assertEquals("a", DayMap.nextStop(pins, isToday = true, now = 99))
        assertEquals("a", DayMap.nextStop(pins, isToday = true, now = 300), "Nothing unchecked after d: the first unchecked")
        assertEquals("a", DayMap.nextStop(pins, isToday = false, now = 300))
        // Another day ignores the clock: the same moment that makes c the next stop today leaves a first.
        assertEquals("a", DayMap.nextStop(pins, isToday = false, now = 100))
    }

    @Test
    fun `next stop is the first pin when every pin is done`() {
        val pins = DayMap.pins(listOf(plan("a", checked = true), plan("b", checked = true)), TravelMode.WALK)
        assertEquals("a", DayMap.nextStop(pins, isToday = false, now = 0))
        assertEquals("a", DayMap.nextStop(pins, isToday = true, now = 0))
    }

    @Test
    fun `caption says next stop only today`() {
        val pins = DayMapVectorFile.pins
        val now =
            DayMapVectorFile
                .rows("nextStop")[0]
                .getValue("now")
                .jsonPrimitive.long // 11:00, next stop B
        val b = pins[1]
        assertEquals(DayMapCaption.NextStop, DayMap.caption(b, pins, isToday = true, now = now))
        assertEquals(DayMapCaption.StopOf(2, 5), DayMap.caption(b, pins, isToday = false, now = now))
        assertEquals(DayMapCaption.StopOf(3, 5), DayMap.caption(pins[2], pins, isToday = true, now = now))
        assertEquals(DayMapCaption.StopOf(1, 5), DayMap.caption(pins[0], pins, isToday = true, now = now))
    }

    @Test
    fun `links follow the vectors`() {
        val rows = DayMapVectorFile.rows("links")
        assertEquals(6, rows.size)
        for (row in rows) {
            val point = TravelPoint(row.getValue("lat").jsonPrimitive.double, row.getValue("lng").jsonPrimitive.double)
            val mode = checkNotNull(TravelMode.fromRaw(row.getValue("mode").jsonPrimitive.content))
            assertEquals(row.getValue("apple").jsonPrimitive.content, DayMap.appleMaps(point, mode))
            assertEquals(row.getValue("google").jsonPrimitive.content, DayMap.googleMaps(point, mode))
        }
    }

    @Test
    fun `map button needs a placed plan`() {
        assertTrue(DayMap.isAvailable(DayMapVectorFile.plans))
        assertTrue(!DayMap.isAvailable(emptyList()))
        assertTrue(!DayMap.isAvailable(listOf(plan("x", at = null))))
        assertTrue(!DayMap.isAvailable(listOf(plan("a", crossedOut = true), plan("x", at = null))))
        assertTrue(DayMap.isAvailable(listOf(plan("x", at = null), plan("a"))))
        assertTrue(TripFeatures.DAY_MAP, "The Map button is switched on")
        assertTrue(
            DayMapVectorFile.root
                .getValue("available")
                .jsonPrimitive.boolean,
        )
    }

    @Test
    fun `links print six decimals and a point whatever the locale`() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals(
                "https://www.google.com/maps/dir/?api=1&destination=51.500000,-0.100000&travelmode=walking",
                DayMap.googleMaps(TravelPoint(51.5, -0.1), TravelMode.WALK),
            )
            assertEquals(
                "https://maps.apple.com/?daddr=-33.868800,151.209300&dirflg=r",
                DayMap.appleMaps(TravelPoint(-33.8688, 151.2093), TravelMode.TRANSIT),
            )
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun `the map sizes follow the design`() {
        assertEquals(360f, DayMapLayout.mapHeight(1000f, accessible = false))
        assertEquals(360f, DayMapLayout.mapHeight(800f, accessible = false), "45% of 800 is exactly 360")
        assertEquals(270f, DayMapLayout.mapHeight(600f, accessible = false), 0.001f)
        assertEquals(210f, DayMapLayout.mapHeight(600f, accessible = true), 0.001f)
        assertEquals(360f, DayMapLayout.mapHeight(2000f, accessible = true))
        assertTrue(!DayMapLayout.isAccessible(1.49f))
        assertTrue(DayMapLayout.isAccessible(1.5f))
        assertTrue(DayMapLayout.isAccessible(2.0f))
    }

    @Test
    fun `the style and attribution are the ones the design names`() {
        assertEquals("https://tiles.openfreemap.org/styles/liberty", DayMapStyle.URL)
        assertEquals("OpenFreeMap © OpenMapTiles © OpenStreetMap contributors", DayMapStyle.ATTRIBUTION)
        assertEquals("https://www.openstreetmap.org/copyright", DayMapStyle.COPYRIGHT_URL)
        assertEquals(3.0, DayMapStyle.MIN_ZOOM)
        assertEquals(18.0, DayMapStyle.MAX_ZOOM)
        assertEquals(15.0, DayMapStyle.STOP_ZOOM)
        assertEquals(32L * 1024 * 1024, DayMapStyle.CACHE_BYTES)
    }

    @Test
    fun `geojson is lng lat with numbers and selection`() {
        val pins = DayMapVectorFile.pins
        val points = Json.parseToJsonElement(DayMapGeoJson.pins(pins, selected = "B")).jsonObject
        assertEquals("FeatureCollection", points.getValue("type").jsonPrimitive.content)
        val features = points.getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(pins.size, features.size)
        for ((feature, pin) in features.zip(pins)) {
            val geometry = feature.getValue("geometry").jsonObject
            assertEquals("Point", geometry.getValue("type").jsonPrimitive.content)
            val coordinates = geometry.getValue("coordinates").jsonArray
            // [lng, lat], as numbers (the JSON primitive isn't quoted).
            assertEquals(pin.point.lng, coordinates[0].jsonPrimitive.double, 1e-9)
            assertEquals(pin.point.lat, coordinates[1].jsonPrimitive.double, 1e-9)
            assertTrue(!coordinates[0].jsonPrimitive.isString && !coordinates[1].jsonPrimitive.isString)
            val properties = feature.getValue("properties").jsonObject
            assertEquals(pin.id, properties.getValue("id").jsonPrimitive.content)
            assertEquals(pin.number, properties.getValue("number").jsonPrimitive.int)
            assertTrue(!properties.getValue("number").jsonPrimitive.isString)
            assertEquals(pin.id == "B", properties.getValue("selected").jsonPrimitive.boolean)
            assertEquals(pin.checked, properties.getValue("checked").jsonPrimitive.boolean)
        }
        // Nothing selected selects nothing.
        val none =
            Json
                .parseToJsonElement(DayMapGeoJson.pins(pins, selected = null))
                .jsonObject
                .getValue("features")
                .jsonArray
        assertTrue(
            none.none {
                it.jsonObject
                    .getValue("properties")
                    .jsonObject
                    .getValue("selected")
                    .jsonPrimitive.boolean
            },
        )
        // A pin's id is escaped, whatever it holds.
        val odd = pins.first().copy(id = "a\"b\\c")
        val escaped =
            Json
                .parseToJsonElement(DayMapGeoJson.pins(listOf(odd), null))
                .jsonObject
                .getValue("features")
                .jsonArray[0]
                .jsonObject
        assertEquals(
            "a\"b\\c",
            escaped
                .getValue("properties")
                .jsonObject
                .getValue("id")
                .jsonPrimitive.content,
        )
        assertEquals(
            """{"type":"FeatureCollection","features":[{"type":"Feature",""" +
                """"properties":{"id":"p","number":1,"selected":true,"checked":false},""" +
                """"geometry":{"type":"Point","coordinates":[-0.100000,51.500000]}}]}""",
            DayMapGeoJson.pins(listOf(DayMapPin("p", 1, "P", HERE, null, false, TravelMode.WALK)), "p"),
        )
    }

    @Test
    fun `the route is a line through the pins in order and empty under two pins`() {
        val pins = DayMapVectorFile.pins
        val route = Json.parseToJsonElement(DayMapGeoJson.route(pins)).jsonObject
        val line =
            route
                .getValue("features")
                .jsonArray
                .single()
                .jsonObject
                .getValue("geometry")
                .jsonObject
        assertEquals("LineString", line.getValue("type").jsonPrimitive.content)
        val coordinates = line.getValue("coordinates").jsonArray.map { it.jsonArray.map { value -> value.jsonPrimitive.double } }
        assertEquals(pins.map { listOf(it.point.lng, it.point.lat) }, coordinates)
        val empty = """{"type":"FeatureCollection","features":[]}"""
        assertEquals(empty, DayMapGeoJson.route(emptyList()))
        assertEquals(empty, DayMapGeoJson.route(pins.take(1)))
    }

    @Test
    fun `web mercator puts the world on 256 pixels`() {
        val origin = WebMercator.worldPx(0.0, 0.0)
        assertEquals(128.0, origin.x, 1e-9)
        assertEquals(128.0, origin.y, 1e-9)
        val west = WebMercator.worldPx(0.0, -180.0)
        assertEquals(0.0, west.x, 1e-9)
        // North is up: a larger latitude has a smaller y.
        assertTrue(WebMercator.worldPx(51.5, 0.0).y < WebMercator.worldPx(40.0, 0.0).y)
        // London, to the pixel, on a 256 px world.
        val london = WebMercator.worldPx(51.5, -0.1)
        assertEquals(127.9289, london.x, 1e-3)
        assertEquals(85.1350, london.y, 1e-3)
        // The poles are clamped to the square, not infinite.
        assertEquals(0.0, WebMercator.worldPx(90.0, 0.0).y, 1e-3)
        assertEquals(256.0, WebMercator.worldPx(-90.0, 0.0).y, 1e-3)
    }

    @Test
    fun `the schematic fits and centres the pins`() {
        // One pin sits at the centre.
        val one = SchematicFit.fit(listOf(TravelPoint(51.5, -0.1)), 400.0, 300.0, 48.0)
        val centre = one.project(TravelPoint(51.5, -0.1))
        assertEquals(200.0, centre.x, 1e-6)
        assertEquals(150.0, centre.y, 1e-6)
        // Two pins land inside the padded box, the larger span filling it.
        val a = TravelPoint(51.50, -0.10)
        val b = TravelPoint(51.52, -0.08)
        val fit = SchematicFit.fit(listOf(a, b), 400.0, 300.0, 48.0)
        val pa = fit.project(a)
        val pb = fit.project(b)
        for (p in listOf(pa, pb)) {
            assertTrue(p.x >= 48.0 - 1e-6 && p.x <= 352.0 + 1e-6, "x ${p.x}")
            assertTrue(p.y >= 48.0 - 1e-6 && p.y <= 252.0 + 1e-6, "y ${p.y}")
        }
        val width = abs(pb.x - pa.x)
        val height = abs(pb.y - pa.y)
        // 0.02 degrees of longitude is narrower in pixels than 0.02 degrees of latitude is tall at 51.5: the height fills 204 px.
        assertEquals(204.0, height, 1e-6)
        assertTrue(width < 304.0)
        // The box is centred, and north is up.
        assertEquals(200.0, (pa.x + pb.x) / 2, 1e-6)
        assertEquals(150.0, (pa.y + pb.y) / 2, 1e-6)
        assertTrue(pb.y < pa.y)
        // Two pins on the same spot behave as one.
        val same = SchematicFit.fit(listOf(a, a), 400.0, 300.0, 48.0)
        assertEquals(150.0, same.project(a).y, 1e-6)
        assertEquals(200.0, same.project(a).x, 1e-6)
        // A pin only 0.0002 degrees from another is spread over the minimum span, not the whole box.
        val close = SchematicFit.fit(listOf(a, TravelPoint(51.5002, -0.1)), 400.0, 300.0, 48.0)
        assertTrue(abs(close.project(a).y - close.project(TravelPoint(51.5002, -0.1)).y) < 204.0 / 5)
        // A pair far apart east to west is limited by the width, inside the padding: 304 px between them, centred.
        val west = TravelPoint(51.5, -0.5)
        val east = TravelPoint(51.5, 0.5)
        val wide = SchematicFit.fit(listOf(west, east), 400.0, 300.0, 48.0)
        assertEquals(48.0, wide.project(west).x, 1e-6)
        assertEquals(352.0, wide.project(east).x, 1e-6)
        assertEquals(150.0, wide.project(west).y, 1e-6)
        // Close east to west too: spread over the minimum span, not the whole box.
        val near = TravelPoint(51.5, -0.0998)
        val close2 = SchematicFit.fit(listOf(HERE, near), 400.0, 300.0, 48.0)
        assertTrue(abs(close2.project(HERE).x - close2.project(near).x) < 304.0 / 5)
        // In a box taller than wide, the width is the limit and the minimum span holds on that axis too.
        val tall = SchematicFit.fit(listOf(HERE, near), 300.0, 400.0, 48.0)
        assertTrue(abs(tall.project(HERE).x - tall.project(near).x) < 204.0 / 8)
        // No pins: a harmless identity.
        assertEquals(SchematicFit(1.0, 0.0, 0.0), SchematicFit.fit(emptyList(), 400.0, 300.0, 48.0))
    }
}

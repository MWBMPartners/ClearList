package com.mwbm.clearlist.feature.trip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.provider.Settings
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.featureslogic.DayMapGeoJson
import com.mwbm.clearlist.core.featureslogic.DayMapPin
import com.mwbm.clearlist.core.featureslogic.DayMapStyle
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.abs
import com.mwbm.clearlist.core.designsystem.R as DesignR

// The Day map's real renderer (holiday plan M9a §3.4): MapLibre Native drawing OpenFreeMap's keyless vector tiles, the route as a dashed
// line layer and the stops as a symbol layer of numbered badges. Device only: no test composes it (they provide RouteSchematic through
// LocalDayMapRenderer, so no test fetches a style or a tile), so it is listed under "Unverified Android code" in STATUS.md until checked.
// It loads only while the sheet is open, for the visible viewport: no offline regions, no prefetch, no background loads.

/** MapLibre, with the schematic taking over (with its footnote) when the style fails to load, as it does offline before the first load. */
internal object MapLibreDayMap : DayMapRenderer {
    @Composable
    override fun Render(
        pins: List<DayMapPin>,
        selected: String?,
        accent: Color,
        focus: DayMapFocus?,
        onSelect: (String) -> Unit,
        modifier: Modifier,
        route: Boolean,
    ) {
        var failed by remember { mutableStateOf(false) }
        if (failed) {
            RouteSchematic(fallback = true).Render(pins, selected, accent, focus, onSelect, modifier, route)
        } else {
            MapLibreSurface(pins, selected, accent, focus, onSelect, { failed = true }, modifier, route)
        }
    }
}

private const val ROUTE_SOURCE = "day-route"
private const val PINS_SOURCE = "day-pins"
private const val ROUTE_LAYER = "day-route-line"
private const val PINS_LAYER = "day-pins-badges"

/** The map's own cache, set once for the process (the ambient cache honours the tiles' HTTP caching). */
private var cacheSet = false

private fun prepare(context: Context) {
    MapLibre.getInstance(context.applicationContext)
    if (!cacheSet) {
        cacheSet = true
        OfflineManager.getInstance(context.applicationContext).setMaximumAmbientCacheSize(DayMapStyle.CACHE_BYTES, null)
    }
}

/** What the map holds between compositions. */
private class MapState {
    var map: MapLibreMap? = null
    var style: Style? by mutableStateOf(null)

    /** The pins the camera was last set round. */
    var framed: List<String>? = null
}

@Composable
private fun MapLibreSurface(
    pins: List<DayMapPin>,
    selected: String?,
    accent: Color,
    focus: DayMapFocus?,
    onSelect: (String) -> Unit,
    onFailed: () -> Unit,
    modifier: Modifier,
    route: Boolean,
) {
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val state = remember { MapState() }
    val currentPins by rememberUpdatedState(pins)
    val currentSelect by rememberUpdatedState(onSelect)
    val currentFailed by rememberUpdatedState(onFailed)
    val view =
        remember {
            prepare(context)
            MapView(context).also { mapView ->
                mapView.onCreate(null)
                // TalkBack reads the list below, and the sheet's description of the map; MapLibre's own views stay out of it.
                mapView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                mapView.addOnDidFailLoadingMapListener { currentFailed() }
                mapView.getMapAsync { map ->
                    state.map = map
                    map.setMinZoomPreference(DayMapStyle.MIN_ZOOM)
                    map.setMaxZoomPreference(DayMapStyle.MAX_ZOOM)
                    // Our own attribution replaces MapLibre's logo and button (OpenFreeMap's terms: it is always visible, bottom start).
                    map.uiSettings.isLogoEnabled = false
                    map.uiSettings.isAttributionEnabled = false
                    map.uiSettings.isCompassEnabled = true
                    map.addOnMapClickListener { point ->
                        val id = pinAt(map, map.projection.toScreenLocation(point))
                        if (id != null) currentSelect(id)
                        id != null
                    }
                    map.setStyle(Style.Builder().fromUri(DayMapStyle.URL)) { style ->
                        style.addSource(GeoJsonSource(ROUTE_SOURCE, DayMapGeoJson.route(emptyList())))
                        style.addSource(GeoJsonSource(PINS_SOURCE, DayMapGeoJson.pins(emptyList(), null)))
                        state.style = style
                    }
                }
            }
        }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, view) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> view.onStart()
                    Lifecycle.Event.ON_RESUME -> view.onResume()
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    Lifecycle.Event.ON_STOP -> view.onStop()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        // The sheet may open with the screen already started and resumed: bring the map up to that.
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    DisposableEffect(view) {
        val low = LowMemory(view)
        context.registerComponentCallbacks(low)
        onDispose { context.unregisterComponentCallbacks(low) }
    }
    val accentArgb = accent.toArgb()
    // The style is up (or the pins changed): the badges, the two sources and, once, the camera.
    val bedInk = Contrast.textOn(accent).toArgb()
    LaunchedEffect(state.style, pins, selected, accentArgb) {
        val style = state.style ?: return@LaunchedEffect
        val map = state.map ?: return@LaunchedEffect
        for (pin in pins) {
            for (on in listOf(
                false,
                true,
            )) {
                style.addImage(
                    imageName(pin.number, on, pin.checked, pin.stay),
                    if (pin.stay) {
                        bed(context, accentArgb, bedInk, density)
                    } else {
                        badge(pin.number, on, pin.checked, accentArgb, density)
                    },
                )
            }
        }
        style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(DayMapGeoJson.route(if (route) pins else emptyList()))
        style.getSourceAs<GeoJsonSource>(PINS_SOURCE)?.setGeoJson(DayMapGeoJson.pins(pins, selected))
        if (style.getLayer(ROUTE_LAYER) == null) {
            style.addLayer(
                LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                    PropertyFactory.lineColor(accent.copy(alpha = LINE_ALPHA).toArgb()),
                    PropertyFactory.lineWidth(LINE_WIDTH),
                    PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                ),
            )
            style.addLayer(
                SymbolLayer(PINS_LAYER, PINS_SOURCE).withProperties(
                    PropertyFactory.iconImage(
                        Expression.concat(
                            Expression.literal("pin-"),
                            Expression.toString(Expression.get("number")),
                            Expression.switchCase(Expression.get("selected"), Expression.literal("-on"), Expression.literal("")),
                            Expression.switchCase(Expression.get("checked"), Expression.literal("-done"), Expression.literal("")),
                            Expression.switchCase(Expression.has("stay"), Expression.literal("-bed"), Expression.literal("")),
                        ),
                    ),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        // The day's map is framed once; Where to stay's again when a place is added or removed.
        val ids = if (route) emptyList() else pins.map { it.id }
        if (state.framed != ids && pins.isNotEmpty()) {
            state.framed = ids
            map.moveCamera(frame(pins, (FRAME_PADDING_DP * density).toInt()))
        }
    }
    // A tapped row asks the camera to centre on its pin (a pin's tap doesn't move it).
    LaunchedEffect(focus, state.map) {
        val map = state.map ?: return@LaunchedEffect
        val pin = focus?.let { asked -> currentPins.firstOrNull { it.id == asked.pin } } ?: return@LaunchedEffect
        val update = CameraUpdateFactory.newLatLngZoom(LatLng(pin.point.lat, pin.point.lng), DayMapStyle.STOP_ZOOM)
        if (animationsOff(context)) map.moveCamera(update) else map.easeCamera(update)
    }
    AndroidView(factory = { view }, modifier = modifier)
}

private const val LINE_ALPHA = 0.7f
private const val LINE_WIDTH = 3f
private const val FRAME_PADDING_DP = 48

/** Where the animator scale is 0 (Remove animations), the camera jumps instead of easing. */
private fun animationsOff(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** Every pin in view with [padding] px round it, or one pin at the stop zoom. */
private fun frame(
    pins: List<DayMapPin>,
    padding: Int,
): org.maplibre.android.camera.CameraUpdate {
    val lats = pins.map { it.point.lat }
    val lngs = pins.map { it.point.lng }
    val tiny = abs(lats.max() - lats.min()) < TINY_SPAN && abs(lngs.max() - lngs.min()) < TINY_SPAN
    if (pins.size == 1 || tiny) {
        return CameraUpdateFactory.newLatLngZoom(LatLng(lats.average(), lngs.average()), DayMapStyle.STOP_ZOOM)
    }
    val bounds = LatLngBounds.Builder().includes(pins.map { LatLng(it.point.lat, it.point.lng) }).build()
    return CameraUpdateFactory.newLatLngBounds(bounds, padding)
}

private const val TINY_SPAN = 1e-4

private fun pinAt(
    map: MapLibreMap,
    point: PointF,
): String? = map.queryRenderedFeatures(point, PINS_LAYER).firstOrNull()?.getStringProperty("id")

private fun imageName(
    number: Int,
    selected: Boolean,
    done: Boolean,
    stay: Boolean,
): String = "pin-$number${if (selected) "-on" else ""}${if (done) "-done" else ""}${if (stay) "-bed" else ""}"

/** A place to stay's marker ([StayMapBed]): the bed on a rounded square of the accent with a white ring, 32 dp. */
private fun bed(
    context: Context,
    accent: Int,
    ink: Int,
    density: Float,
): Bitmap {
    val size = (32 * density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val ring = 2 * density
    val radius = 8 * density
    paint.color = android.graphics.Color.WHITE
    canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, paint)
    paint.color = accent
    canvas.drawRoundRect(ring, ring, size - ring, size - ring, radius - ring, radius - ring, paint)
    ContextCompat.getDrawable(context, DesignR.drawable.ic_sym_king_bed_fill)?.mutate()?.let { glyph ->
        val inset = (7 * density).toInt()
        glyph.setTint(ink)
        glyph.setBounds(inset, inset, size - inset, size - inset)
        glyph.draw(canvas)
    }
    return bitmap
}

/** Releases the map's memory when the system asks. */
private class LowMemory(
    private val view: MapView,
) : android.content.ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onLowMemory() = view.onLowMemory()

    override fun onTrimMemory(level: Int) = Unit
}

/**
 * A numbered badge as the sheet draws it (DayMapBadge): an accent disc with a white ring, 28 dp, or 36 dp with a thicker ring when
 * selected; done, faded to 55% with a tick. Drawn here once per number, so the map needs none of the style's glyph fonts.
 */
private fun badge(
    number: Int,
    selected: Boolean,
    done: Boolean,
    accent: Int,
    density: Float,
): Bitmap {
    val size = ((if (selected) 36 else 28) * density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val alpha = if (done) (DONE_ALPHA * 255).toInt() else 255
    val ring = (if (selected) 3 else 2) * density
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.style = Paint.Style.FILL
    paint.color = accent
    paint.alpha = alpha
    canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = ring
    paint.color = android.graphics.Color.WHITE
    paint.alpha = alpha
    canvas.drawCircle(size / 2f, size / 2f, size / 2f - ring / 2f, paint)
    paint.style = Paint.Style.FILL
    paint.alpha = alpha
    if (done) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val c = size / 2f
        val u = size / 28f * 4f
        val path = android.graphics.Path()
        path.moveTo(c - 1.5f * u, c)
        path.lineTo(c - 0.4f * u, c + 1.1f * u)
        path.lineTo(c + 1.6f * u, c - 1.2f * u)
        canvas.drawPath(path, paint)
    } else {
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 13 * density
        paint.textAlign = Paint.Align.CENTER
        val metrics = paint.fontMetrics
        canvas.drawText(number.toString(), size / 2f, size / 2f - (metrics.ascent + metrics.descent) / 2f, paint)
    }
    return bitmap
}

private const val DONE_ALPHA = 0.55f

package com.mwbm.clearlist.wear

import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.expression.VersionBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.renderer.TileRenderer
import androidx.wear.tiles.testing.TestTileClient
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.util.concurrent.ListenableFuture
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.wear.tile.ClearlistTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executor

/**
 * The Tile (M13d) as Wear OS asks for it ([TestTileClient] binding [ClearlistTileService]) on a large round and a
 * square watch: the featured list's name, "2 of 5" and the next items still to get, "All Done!" once they're all
 * ticked, or "Open Clearlist on your phone to sync"; a tap opens the watch app on the list. Each is drawn by Wear OS's
 * own renderer (Tiles' `TileRenderer`) to src/test/screenshots/tile/<state>-<round|square>.png. iOS's Watch app has no
 * complication, so there's no iOS reference.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClearlistTileTest(
    private val shape: String,
) {
    private val app = ApplicationProvider.getApplicationContext<ClearlistWatchApp>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val round = shape == "round"
    private val size = if (round) 227 else 180

    @After
    fun stop() {
        scope.cancel()
    }

    private fun <T> ListenableFuture<T>.await(): T {
        val deadline = System.currentTimeMillis() + 10_000
        while (!isDone) {
            check(System.currentTimeMillis() < deadline) { "The Tile didn't answer" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return get()
    }

    private val device =
        DeviceParametersBuilders.DeviceParameters
            .Builder()
            .setScreenWidthDp(size)
            .setScreenHeightDp(size)
            .setScreenDensity(2f)
            .setFontScale(1f)
            .setScreenShape(if (round) DeviceParametersBuilders.SCREEN_SHAPE_ROUND else DeviceParametersBuilders.SCREEN_SHAPE_RECT)
            .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
            .setRendererSchemaVersion(
                VersionBuilders.VersionInfo
                    .Builder()
                    .setMajor(1)
                    .setMinor(600)
                    .build(),
            ).build()

    /** The Tile Wear OS gets, with the phone's last lists [lists] (none: a new watch). */
    private fun requestTile(lists: PhoneListsContext?): LayoutElementBuilders.Layout {
        app.graph = WatchGraph(InMemoryBlobStore(), InMemoryBlobStore(), FakeWatchPhone(last = lists), scope)
        runBlocking { app.graph.started() }
        val client = TestTileClient(ClearlistTileService(), Executor { it.run() })
        val tile =
            client
                .requestTile(
                    RequestBuilders.TileRequest
                        .Builder()
                        .setDeviceConfiguration(device)
                        .build(),
                ).await()
        return checkNotNull(
            tile.tileTimeline
                ?.timelineEntries
                ?.single()
                ?.layout,
        )
    }

    private fun texts(element: LayoutElementBuilders.LayoutElement?): List<String> =
        when (element) {
            is LayoutElementBuilders.Text -> listOfNotNull(element.text?.value)
            is LayoutElementBuilders.Box -> element.contents.flatMap(::texts)
            is LayoutElementBuilders.Column -> element.contents.flatMap(::texts)
            is LayoutElementBuilders.Row -> element.contents.flatMap(::texts)
            else -> emptyList()
        }

    private fun launches(element: LayoutElementBuilders.LayoutElement?): List<ActionBuilders.AndroidActivity> {
        val modifiers: ModifiersBuilders.Modifiers? =
            when (element) {
                is LayoutElementBuilders.Box -> element.modifiers
                is LayoutElementBuilders.Column -> element.modifiers
                is LayoutElementBuilders.Row -> element.modifiers
                is LayoutElementBuilders.Text -> element.modifiers
                else -> null
            }
        val own = listOfNotNull((modifiers?.clickable?.onClick as? ActionBuilders.LaunchAction)?.androidActivity)
        val children =
            when (element) {
                is LayoutElementBuilders.Box -> element.contents
                is LayoutElementBuilders.Column -> element.contents
                is LayoutElementBuilders.Row -> element.contents
                else -> emptyList()
            }
        return own + children.flatMap(::launches)
    }

    private fun opens(layout: LayoutElementBuilders.Layout): Set<String?> {
        val activities = launches(layout.root)
        assertTrue(activities.isNotEmpty())
        assertTrue(activities.all { it.className == WatchActivity::class.java.name && it.packageName == app.packageName })
        return activities.map { (it.keyToExtraMapping[WatchActivity.EXTRA_LIST_ID] as? ActionBuilders.AndroidStringExtra)?.value }.toSet()
    }

    /** Draws [layout] as a watch would, on a black watch face of the Tile's size. */
    private fun capture(
        state: String,
        layout: LayoutElementBuilders.Layout,
    ) {
        RuntimeEnvironment.setQualifiers(
            "w${size}dp-h${size}dp-small-notlong-${if (round) "round" else "notround"}-watch-xhdpi-keyshidden-nonav",
        )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var screen: FrameLayout
            lateinit var drawn: ListenableFuture<*>
            scenario.onActivity { activity ->
                screen = FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
                activity.setContentView(
                    screen,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                val renderer = TileRenderer(activity, Executor { it.run() }) {}
                drawn =
                    renderer.inflateAsync(
                        layout,
                        ResourceBuilders.Resources
                            .Builder()
                            .setVersion("1")
                            .build(),
                        screen,
                    )
            }
            drawn.await()
            shadowOf(Looper.getMainLooper()).idle()
            // The capture copies the frame the window last committed: wait for one of what's there now
            // (`:testing:screenshot`'s awaitWindowsDrawn, for a window without Compose).
            var committed = false
            val deadline = System.currentTimeMillis() + 5_000
            while (!committed) {
                check(System.currentTimeMillis() < deadline) { "The window committed no frame" }
                scenario.onActivity { activity ->
                    activity.window.decorView.viewTreeObserver
                        .registerFrameCommitCallback { committed = true }
                    activity.window.decorView.invalidate()
                }
                repeat(20) {
                    if (!committed) {
                        shadowOf(Looper.getMainLooper()).idle()
                        Thread.sleep(1)
                    }
                }
            }
            scenario.onActivity { it.window.decorView.captureRoboImage("src/test/screenshots/tile/$state-$shape.png") }
        }
    }

    @Test
    fun `the featured list's count and next items, opening the list`() {
        val layout = requestTile(WatchGallery.context())
        val texts = texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("🛒 Groceries", "2 of 5", "Milk\nBananas\nCheddar")))
        assertEquals(setOf(WatchGallery.GROCERIES), opens(layout))
        capture("progress", layout)
    }

    @Test
    fun `every item ticked reads All Done`() {
        val layout = requestTile(WatchGallery.context(WatchGallery.lists(done = true)))
        val texts = texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("🛒 Groceries", "All Done!", "Groceries is complete")))
        assertEquals(setOf(WatchGallery.GROCERIES), opens(layout))
        capture("done", layout)
    }

    @Test
    fun `with no lists it asks to open Clearlist on the phone, and opens the app`() {
        val layout = requestTile(null)
        val texts = texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("ClearList", "Open Clearlist on\nyour phone to sync")))
        assertEquals(setOf<String?>(null), opens(layout))
        capture("empty", layout)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shapes(): List<Array<Any>> = listOf(arrayOf("round"), arrayOf("square"))
    }
}

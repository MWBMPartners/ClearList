package com.mwbm.clearlist.wear

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.StateBuilders
import androidx.wear.protolayout.expression.VersionBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileService
import androidx.wear.tiles.renderer.TileRenderer
import androidx.wear.tiles.testing.TestTileClient
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.util.concurrent.ListenableFuture
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.Executor

/** Asks a Tile service for its layout as Wear OS does ([TestTileClient]) and draws it as a watch does ([TileRenderer]). */
class TileHarness(
    private val round: Boolean,
) {
    val app: ClearlistWatchApp = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val size = if (round) 227 else 180
    val shape = if (round) "round" else "square"
    lateinit var phone: FakeWatchPhone

    fun close() = scope.cancel()

    fun <T> ListenableFuture<T>.await(): T {
        val deadline = System.currentTimeMillis() + 10_000
        while (!isDone) {
            check(System.currentTimeMillis() < deadline) { "The Tile didn't answer" }
            MainLooper.idle()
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

    /** A new watch whose phone last left [lists]; the graph is the app's. */
    fun start(lists: PhoneListsContext?) {
        phone = FakeWatchPhone(last = lists)
        app.graph = WatchGraph(InMemoryBlobStore(), InMemoryBlobStore(), phone, scope)
        runBlocking { app.graph.started() }
    }

    /** The layout [service] answers with; [clicked] is a chip's id, as a tap on it sends it. */
    fun request(
        service: TileService,
        clicked: String? = null,
    ): LayoutElementBuilders.Layout {
        val client = TestTileClient(service, Executor { it.run() })
        val state =
            if (clicked == null) {
                StateBuilders.State.Builder().build()
            } else {
                StateBuilders.State.fromProto(
                    androidx.wear.protolayout.proto.StateProto.State
                        .newBuilder()
                        .setLastClickableId(clicked)
                        .build(),
                )
            }
        val tile =
            client
                .requestTile(
                    RequestBuilders.TileRequest
                        .Builder()
                        .setDeviceConfiguration(device)
                        .setCurrentState(state)
                        .build(),
                ).await()
        return checkNotNull(
            tile.tileTimeline
                ?.timelineEntries
                ?.single()
                ?.layout,
        )
    }

    fun texts(element: LayoutElementBuilders.LayoutElement?): List<String> =
        when (element) {
            is LayoutElementBuilders.Text -> listOfNotNull(element.text?.value)
            is LayoutElementBuilders.Box -> element.contents.flatMap(::texts)
            is LayoutElementBuilders.Column -> element.contents.flatMap(::texts)
            is LayoutElementBuilders.Row -> element.contents.flatMap(::texts)
            else -> emptyList()
        }

    /** Every clickable id in the layout (a chip's), in order. */
    fun clickableIds(element: LayoutElementBuilders.LayoutElement?): List<String> {
        val modifiers: ModifiersBuilders.Modifiers? =
            when (element) {
                is LayoutElementBuilders.Box -> element.modifiers
                is LayoutElementBuilders.Column -> element.modifiers
                is LayoutElementBuilders.Row -> element.modifiers
                is LayoutElementBuilders.Text -> element.modifiers
                else -> null
            }
        val own = listOfNotNull(modifiers?.clickable?.id?.takeIf { it.isNotEmpty() })
        val children =
            when (element) {
                is LayoutElementBuilders.Box -> element.contents
                is LayoutElementBuilders.Column -> element.contents
                is LayoutElementBuilders.Row -> element.contents
                else -> emptyList()
            }
        return own + children.flatMap(::clickableIds)
    }

    /** Draws [layout] as a watch would, on a black face of the Tile's size, to [path]. */
    fun capture(
        path: String,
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
                            .setVersion("2")
                            .build(),
                        screen,
                    )
            }
            drawn.await()
            MainLooper.idle()
            commitFrame(scenario)
            scenario.onActivity { it.window.decorView.captureRoboImage(path) }
        }
    }

    /** Draws [make]'s view on a black face of [px] dp square to [path] (the complications' ComplicationDrawable). */
    fun captureView(
        path: String,
        px: Int,
        make: (android.content.Context) -> android.view.View,
    ) {
        RuntimeEnvironment.setQualifiers("w${px}dp-h${px}dp-small-notlong-notround-watch-xhdpi-keyshidden-nonav")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val screen = FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
                screen.addView(
                    make(activity),
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                activity.setContentView(
                    screen,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
            MainLooper.idle()
            commitFrame(scenario)
            scenario.onActivity { it.window.decorView.captureRoboImage(path) }
        }
    }

    /** The capture copies the frame the window last committed: wait for one of what's there now. */
    private fun commitFrame(scenario: ActivityScenario<ComponentActivity>) {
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
                    MainLooper.idle()
                    Thread.sleep(1)
                }
            }
        }
    }

    companion object {
        /** Every style on the round watch, and on the square one. */
        fun looks(): List<Array<Any>> = listOf("round", "square").flatMap { shape -> AppStyle.entries.map { arrayOf<Any>(shape, it.raw) } }
    }
}

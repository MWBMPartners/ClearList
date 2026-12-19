package com.mwbm.clearlist.wear

import android.app.Application
import androidx.wear.tiles.TileService
import com.mwbm.clearlist.wear.complication.WatchComplications
import com.mwbm.clearlist.wear.tile.ChoresTileService
import com.mwbm.clearlist.wear.tile.ClearlistTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.mwbm.clearlist.wear.standalone.StandaloneRuntime
import kotlinx.coroutines.runBlocking
import java.io.File

/** The watch app (iOS `ClearlistWatchApp`): its one [WatchGraph]. */
class ClearlistWatchApp : Application() {
    /** The standalone watch's pieces (W42), null unless the build's switch is on and the person chose to use it without a phone. */
    var standalone: StandaloneRuntime? = null
        private set

    /** Replaceable before first use, so tests can give the app a phone of their own. */
    var graph: WatchGraph by ResettableLazy { makeGraph() }

    /** A new graph: with the phone's Data Layer, or (switch on, no phone, chosen) the server in its place. */
    fun makeGraph(): WatchGraph {
        val folder = File(filesDir, "watch")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dataLayer = DataLayerWatchPhone(this)
        standalone =
            if (BuildConfig.WATCH_STANDALONE) {
                StandaloneRuntime.create(this, scope, phoneInstalled = runBlocking { dataLayer.isPhoneInstalled() })
            } else {
                null
            }
        return WatchGraph(
            outboxStorage = FileBlobStore(File(folder, "outbox.json")),
            listsStorage = FileBlobStore(File(folder, "lists.json")),
            phone = standalone?.phone ?: dataLayer,
            standalone = standalone?.phone,
            scope = scope,
            // What the Tiles and complications show has changed (W40): they are asked again, not polled.
            tilesChanged = {
                TileService.getUpdater(this).requestUpdate(ClearlistTileService::class.java)
                TileService.getUpdater(this).requestUpdate(ChoresTileService::class.java)
                WatchComplications.requestUpdates(this)
            },
        )
    }
}

/** `lazy`, with a setter. */
class ResettableLazy<T : Any>(
    private val make: () -> T,
) {
    private var value: T? = null

    @Synchronized
    operator fun getValue(
        owner: Any,
        property: kotlin.reflect.KProperty<*>,
    ): T = value ?: make().also { value = it }

    @Synchronized
    operator fun setValue(
        owner: Any,
        property: kotlin.reflect.KProperty<*>,
        newValue: T,
    ) {
        value = newValue
    }
}

/** The app's graph from any of its components. */
val android.content.Context.watchGraph: WatchGraph get() = (applicationContext as ClearlistWatchApp).graph

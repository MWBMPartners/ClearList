package com.mwbm.clearlist.wear

import android.app.Application
import androidx.wear.tiles.TileService
import com.mwbm.clearlist.wear.tile.ClearlistTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** The watch app (iOS `ClearlistWatchApp`): its one [WatchGraph]. */
class ClearlistWatchApp : Application() {
    /** Replaceable before first use, so tests can give the app a phone of their own. */
    var graph: WatchGraph by ResettableLazy {
        val folder = File(filesDir, "watch")
        WatchGraph(
            outboxStorage = FileBlobStore(File(folder, "outbox.json")),
            listsStorage = FileBlobStore(File(folder, "lists.json")),
            phone = DataLayerWatchPhone(this),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            tilesChanged = { TileService.getUpdater(this).requestUpdate(ClearlistTileService::class.java) },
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

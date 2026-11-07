package com.mwbm.clearlist.wear

import android.os.Bundle
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchSnapshotJson
import com.mwbm.clearlist.core.wear.WatchState

/**
 * A debug build's launch arguments (as the iOS Watch gallery's `-ClearlistWatchGallery <screen>`,
 * tools/ios_gallery_watch.patch): `--es ClearlistWatchGallery lists` hands the session the gallery's lists as if the
 * phone had sent them, so the watch app and its Tile can be seen and ticked on an emulator no phone is paired with.
 * Release builds read nothing (src/release).
 */
object WatchLaunchArguments {
    const val GALLERY = "ClearlistWatchGallery"

    suspend fun apply(
        extras: Bundle?,
        graph: WatchGraph,
    ) {
        val screen = extras?.getString(GALLERY) ?: return
        graph.listsChanged(if (screen == "signed-out") PhoneListsContext("", null, "", 0.0).toMap() else WatchGallery.context().toMap())
    }
}

/** The iOS Watch gallery's lists (tools/ios_gallery_watch.patch, `WatchGallery`), for screens and screenshots alike. */
object WatchGallery {
    const val GROCERIES = "8F6C7A5E-1B2C-4D3E-9F00-112233445566"

    private fun item(
        id: Int,
        name: String,
        emoji: String,
        quantity: Double = 1.0,
        unit: String = "each",
        checked: Boolean = false,
    ) = WatchItemSnapshot("0A1B2C3D-0000-4000-8000-00000000000$id", name, emoji, quantity, unit, checked)

    fun groceries(
        done: Boolean = false,
        readOnly: Boolean = false,
    ) = WatchListSnapshot(
        id = GROCERIES,
        name = "Groceries",
        emoji = "🛒",
        accentColorHex = "#34C759",
        isPinned = true,
        items =
            listOf(
                item(1, "Milk", "🥛", 2.0, "L", checked = done),
                item(2, "Sourdough", "🍞", checked = true),
                item(3, "Bananas", "🍌", 6.0, checked = done),
                item(4, "Eggs", "🥚", 12.0, checked = true),
                item(5, "Cheddar", "🧀", 200.0, "g", checked = done),
            ),
        accountScope = "gallery",
        isReadOnly = readOnly,
    )

    val loved =
        WatchListSnapshot(
            id = "loml",
            name = "Things to do with the LOML",
            emoji = "❤️",
            accentColorHex = "#FF2D55",
            isPinned = false,
            items = (1..8).map { item(it, "Idea $it", "") },
            accountScope = "gallery",
            isReadOnly = false,
        )

    val packing =
        WatchListSnapshot(
            "packing",
            "Generic packing",
            "🧳",
            "#FF9500",
            true,
            items = emptyList(),
            accountScope = "gallery",
            isReadOnly = false,
        )

    fun lists(
        done: Boolean = false,
        readOnly: Boolean = false,
    ) = listOf(loved, groceries(done, readOnly), packing)

    fun state(
        done: Boolean = false,
        readOnly: Boolean = false,
        ready: Boolean = true,
        error: String? = null,
    ) = WatchState(lists(done, readOnly), GROCERIES, isReadyForChanges = ready, syncError = error)

    fun context(lists: List<WatchListSnapshot> = lists()) =
        PhoneListsContext("gallery", WatchSnapshotJson.encode(lists), GROCERIES, System.currentTimeMillis() / 1000.0)
}

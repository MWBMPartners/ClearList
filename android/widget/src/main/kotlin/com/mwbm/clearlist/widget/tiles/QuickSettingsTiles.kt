package com.mwbm.clearlist.widget.tiles

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.R
import com.mwbm.clearlist.widget.WidgetEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What a Quick Settings tile shows and does (docs/widgets/DESIGN.md W23, §5.7; iOS's Add to List and Start Shopping Controls):
 * its label, a subtitle that names the list (never while the device is locked, W13 and W25), whether it works, and the link
 * a tap opens. Pure, so it is tested without a tile.
 */
internal data class TileModel(
    val label: String,
    /** The list's name, or "Open ClearList" with no list; null while the device is locked. */
    val subtitle: String?,
    val available: Boolean,
    /** `clearlist://add?list=` or `shop?list=`; null when the tile is unavailable. */
    val link: String?,
)

internal object QuickSettingsTiles {
    /** The Add Item tile's list: the primary writable list (the grocery list when there is one), where the person can add. */
    fun addTarget(data: WidgetData): WidgetListSnapshot? =
        WidgetListSnapshot.primary(data.lists.filter { it.allowsChanges && it.canAdd != false }, data.groceryId.ifEmpty { null })

    /** The Start Shopping tile's list: the app's grocery list (the primary writable list, when that is one), else the first writable grocery list. */
    fun shopTarget(data: WidgetData): WidgetListSnapshot? =
        data.lists.firstOrNull { it.id.equals(data.groceryId, ignoreCase = true) && it.allowsChanges }
            ?: data.lists.firstOrNull { it.listType == "grocery" && it.allowsChanges }

    fun add(
        data: WidgetData,
        locked: Boolean,
        label: String,
        noList: String,
    ): TileModel = model(addTarget(data), "clearlist://add?list=", locked, label, noList)

    fun shop(
        data: WidgetData,
        locked: Boolean,
        label: String,
        noList: String,
    ): TileModel = model(shopTarget(data), "clearlist://shop?list=", locked, label, noList)

    private fun model(
        target: WidgetListSnapshot?,
        prefix: String,
        locked: Boolean,
        label: String,
        noList: String,
    ): TileModel =
        when {
            target == null -> TileModel(label, if (locked) null else noList, available = false, link = null)
            else -> TileModel(label, if (locked) null else target.name, available = true, link = prefix + target.id)
        }

    /** The intent a tap sends: the app's own link, inside the app (the package is set, so no other app can take it). */
    fun intent(
        context: Context,
        link: String,
    ): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Quick Settings ▸ Add Item (docs/widgets/DESIGN.md W23): opens the list with its add bar focused. */
public class AddItemTileService : ClearlistTileService() {
    override val icon: Int = R.drawable.ic_qs_add

    override fun model(
        data: WidgetData,
        locked: Boolean,
    ): TileModel = QuickSettingsTiles.add(data, locked, getString(R.string.tile_add_item), getString(R.string.tile_open_clearlist))
}

/** Quick Settings ▸ Start Shopping (docs/widgets/DESIGN.md W23): opens the grocery list in Shopping Mode. */
public class StartShoppingTileService : ClearlistTileService() {
    override val icon: Int = R.drawable.ic_qs_cart

    override fun model(
        data: WidgetData,
        locked: Boolean,
    ): TileModel = QuickSettingsTiles.shop(data, locked, getString(R.string.tile_start_shopping), getString(R.string.tile_open_clearlist))
}

/**
 * The shared half of the two tiles. A tile is drawn when it comes into view, from the lists as they are now. A tap starts the
 * link and collapses the shade (API 34 and later take a `PendingIntent`); while the device is locked it first asks to unlock.
 */
public abstract class ClearlistTileService : TileService() {
    private var scope: CoroutineScope? = null
    private var current: TileModel? = null

    internal abstract val icon: Int

    internal abstract fun model(
        data: WidgetData,
        locked: Boolean,
    ): TileModel

    override fun onStartListening() {
        val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = work
        work.launch {
            val graph = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)
            val data = graph.widgetLists().data.first()
            val shown = model(data, isLocked)
            current = shown
            val tile = qsTile ?: return@launch
            tile.label = shown.label
            tile.icon = Icon.createWithResource(this@ClearlistTileService, icon)
            tile.state = if (shown.available) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = shown.subtitle
            tile.updateTile()
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onClick() {
        val link = current?.link ?: return
        val start = { open(link) }
        if (isLocked) unlockAndRun(start) else start()
    }

    // Below API 34 only (the branch above uses a PendingIntent from there on).
    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open(link: String) {
        val intent = QuickSettingsTiles.intent(this, link)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            startActivityAndCollapse(intent)
        }
    }

    internal companion object {
        /** The tile's component, for the manifest check. */
        fun component(
            context: Context,
            service: Class<out TileService>,
        ): ComponentName = ComponentName(context, service)
    }
}

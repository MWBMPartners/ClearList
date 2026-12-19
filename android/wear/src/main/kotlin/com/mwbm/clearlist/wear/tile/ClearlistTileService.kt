package com.mwbm.clearlist.wear.tile

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.material3.CardColors
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.titleCard
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile
import androidx.wear.tiles.timeline
import androidx.wear.tiles.timelineEntry
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.HexColor
import com.mwbm.clearlist.core.wear.WatchStyleColors
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.compactButton
import com.mwbm.clearlist.core.wear.WatchTile
import com.mwbm.clearlist.wear.R
import com.mwbm.clearlist.wear.WatchActivity
import com.mwbm.clearlist.wear.watchGraph

/**
 * The Tile (M13d; [WatchTile]): the list the watch features, "2 of 5" in its colour and the next items still to get,
 * "All Done!" once they're all ticked, or the watch's "Open Clearlist on your phone to sync". A tap opens the list
 * (the app, with none). The watch asks for it again whenever the lists it shows change (`WatchGraph`'s tilesChanged).
 */
class ClearlistTileService : Material3TileService(allowDynamicTheme = false) {
    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val graph = watchGraph
        graph.started()
        // A chip's tap comes back as lastClickableId (W40): queue it, and answer with the layout it makes.
        WatchTileClicks.handle(graph.session, requestParams.currentState.lastClickableId)
        val state = graph.session.state.value
        return tile(timeline(timelineEntry(clearlistTile(context, WatchTile.of(state), state.style))), resourcesVersion = RESOURCES_VERSION)
    }
}

/** The Tiles' resources version (W40): 2, with the Tick and Approve chips. */
const val RESOURCES_VERSION: String = "2"

/** The Tile's layout for [content]. */
fun MaterialScope.clearlistTile(
    context: Context,
    content: WatchTile,
    style: AppStyle = AppStyle.NATIVE,
): LayoutElement {
    val open = openClickable(context, (content as? WatchTile.Progress)?.listId ?: (content as? WatchTile.AllDone)?.listId)
    val colors = cardColors(style)
    return when (content) {
        WatchTile.NoLists ->
            primaryLayout(
                titleSlot = { text(context.getString(R.string.app_name).layoutString) },
                mainSlot = {
                    text(
                        context.getString(R.string.watch_empty).layoutString,
                        typography = Typography.BODY_MEDIUM,
                        color = SECONDARY.argb,
                        maxLines = 3,
                    )
                },
                onClick = open,
            )
        is WatchTile.Progress ->
            primaryLayout(
                titleSlot = { text("${content.emoji} ${content.name}".trim().layoutString) },
                bottomSlot =
                    content.tick?.let { top ->
                        { chip(context.getString(R.string.tile_tick), clickable(WatchTile.tickId(top)), style, top.accentColorHex) }
                    },
                mainSlot = {
                    titleCard(
                        onClick = open,
                        title = {
                            text(
                                context.getString(R.string.watch_progress, content.checked, content.total).layoutString,
                                color = WatchStyleColors.ring(content.accentColorHex, style).argb,
                            )
                        },
                        content =
                            content.next.takeIf { it.isNotEmpty() }?.let { next ->
                                { text(next.joinToString("\n").layoutString, maxLines = next.size, typography = Typography.BODY_SMALL) }
                            },
                        colors = colors,
                    )
                },
                onClick = open,
            )
        // The Chores Tile's states are drawn by [choresTile].
        is WatchTile.ChoresApprove, is WatchTile.ChoresMine, WatchTile.ChoresNone -> choresTile(context, content, style)
        is WatchTile.AllDone ->
            primaryLayout(
                titleSlot = { text("${content.emoji} ${content.name}".trim().layoutString) },
                mainSlot = {
                    titleCard(
                        onClick = open,
                        title = { text(context.getString(R.string.watch_all_done).layoutString) },
                        content = {
                            text(
                                context.getString(R.string.watch_is_complete, content.name).layoutString,
                                maxLines = 2,
                                typography = Typography.BODY_SMALL,
                            )
                        },
                        colors = colors,
                    )
                },
                onClick = open,
            )
    }
}

/** A Tile's card in [style]: Native's own platter as it was, else the style's dark surface and text. */
internal fun cardColors(style: AppStyle): CardColors =
    CardColors(
        backgroundColor = WatchStyleColors.surface(style).argb,
        titleColor = (if (style == AppStyle.NATIVE) WHITE else WatchStyleColors.text(style)).argb,
        contentColor = WatchStyleColors.secondary(style).argb,
    )

/** A chip's tap, asking the tile again with [id] as `lastClickableId` (W40). */
internal fun clickable(id: String): Clickable =
    Clickable
        .Builder()
        .setId(id)
        .setOnClick(ActionBuilders.LoadAction.Builder().build())
        .build()

/**
 * The Tick and Approve chips (W40, §3.3 "Wear tiles"): a Wear chip filled with the dark surface of Soft and Compact, the list's
 * `widgetFill` for Tint and Native's platter, and for Ledger a black chip with white text on the rules (the protolayout has no outline).
 */
internal fun MaterialScope.chip(
    label: String,
    onClick: Clickable,
    style: AppStyle,
    listHex: String,
): LayoutElement {
    val fill =
        when (style) {
            AppStyle.LEDGER -> 0xFF000000.toInt()
            AppStyle.TINT -> WatchStyleColors.widgetFill(listHex)
            else -> WatchStyleColors.surface(style)
        }
    val ink = if (style == AppStyle.NATIVE) WHITE else WatchStyleColors.text(style)
    return compactButton(
        onClick = onClick,
        labelContent = { text(label.layoutString, color = ink.argb) },
        colors = ButtonColors(fill.argb, ink.argb, ink.argb, ink.argb),
    )
}

/** Opens the watch app on [listId] (on Home without one). */
fun openClickable(
    context: Context,
    listId: String?,
): Clickable {
    val activity =
        ActionBuilders.AndroidActivity
            .Builder()
            .setPackageName(context.packageName)
            .setClassName(WatchActivity::class.java.name)
            .apply {
                listId?.let {
                    addKeyToExtraMapping(
                        WatchActivity.EXTRA_LIST_ID,
                        ActionBuilders.AndroidStringExtra
                            .Builder()
                            .setValue(it)
                            .build(),
                    )
                }
            }.build()
    return Clickable
        .Builder()
        .setId(if (listId == null) "open" else "open-list")
        .setOnClick(
            ActionBuilders.LaunchAction
                .Builder()
                .setAndroidActivity(activity)
                .build(),
        ).build()
}

/** The watch app's colours (`WatchColors`), as the Tile's renderer takes them. */
private val ROW = 0xFF222223.toInt()
private val WHITE = 0xFFFFFFFF.toInt()
private val SECONDARY = 0xFF8E8E93.toInt()

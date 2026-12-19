package com.mwbm.clearlist.wear.tile

import android.content.Context
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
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
import com.mwbm.clearlist.core.wear.WatchStyleColors
import com.mwbm.clearlist.core.wear.WatchTile
import com.mwbm.clearlist.wear.R
import com.mwbm.clearlist.wear.watchGraph

/**
 * The Chores Tile (docs/widgets/DESIGN.md W40, §9.2): "N to approve" with Approve for an admin, or the child's count left and top
 * chore with Tick. Its chips come back as `approve:<list>:<item>` and `tick:<list>:<item>` ([WatchTileClicks]), and a tap on the
 * card opens the watch app.
 */
class ChoresTileService : Material3TileService(allowDynamicTheme = false) {
    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val graph = watchGraph
        graph.started()
        WatchTileClicks.handle(graph.session, requestParams.currentState.lastClickableId)
        val state = graph.session.state.value
        return tile(
            timeline(timelineEntry(choresTile(context, WatchTile.chores(state), state.style))),
            resourcesVersion = RESOURCES_VERSION,
        )
    }
}

/** The Chores Tile's layout for [content] in [style]. */
fun MaterialScope.choresTile(
    context: Context,
    content: WatchTile,
    style: AppStyle = AppStyle.NATIVE,
): LayoutElement {
    val colors = cardColors(style)
    val secondary = WatchStyleColors.secondary(style).argb
    return when (content) {
        is WatchTile.ChoresApprove -> {
            val top = content.top
            primaryLayout(
                titleSlot = { text(context.getString(R.string.chores_tile_label).layoutString) },
                mainSlot = {
                    titleCard(
                        onClick = openClickable(context, null),
                        title = {
                            text(
                                context.getString(R.string.tile_to_approve, content.count).layoutString,
                                color = WatchStyleColors.ring(top.accentColorHex, style).argb,
                            )
                        },
                        content = {
                            text(
                                listOfNotNull("${top.emoji} ${top.name}".trim(), top.by?.let { context.getString(R.string.watch_by, it) })
                                    .joinToString("\n")
                                    .layoutString,
                                maxLines = 2,
                                typography = Typography.BODY_SMALL,
                            )
                        },
                        colors = colors,
                    )
                },
                bottomSlot = {
                    chip(
                        context.getString(R.string.tile_approve),
                        clickable(WatchTile.approveId(top)),
                        style,
                        top.accentColorHex,
                    )
                },
                onClick = openClickable(context, null),
            )
        }
        is WatchTile.ChoresMine -> {
            val top = content.top
            val hex = top?.accentColorHex ?: "#34C759"
            primaryLayout(
                titleSlot = { text(context.getString(R.string.chores_tile_label).layoutString) },
                mainSlot = {
                    titleCard(
                        onClick = openClickable(context, null),
                        title = {
                            text(
                                (
                                    if (content.left == 0 && content.waiting == 0) {
                                        context.getString(R.string.tile_all_chores_done)
                                    } else {
                                        context.getString(R.string.tile_chores_left, content.left)
                                    }
                                ).layoutString,
                                color = WatchStyleColors.ring(hex, style).argb,
                            )
                        },
                        content = {
                            text(
                                listOfNotNull(
                                    top?.let { "${it.emoji} ${it.name}".trim() },
                                    content.waiting.takeIf { it > 0 }?.let { context.getString(R.string.tile_chores_waiting, it) },
                                ).joinToString(
                                    "\n",
                                ).ifEmpty { context.getString(R.string.watch_progress, content.done, content.total) }
                                    .layoutString,
                                maxLines = 2,
                                typography = Typography.BODY_SMALL,
                                color = secondary,
                            )
                        },
                        colors = colors,
                    )
                },
                bottomSlot =
                    top?.let { t ->
                        { chip(context.getString(R.string.tile_tick), clickable(WatchTile.tickId(t)), style, t.accentColorHex) }
                    },
                onClick = openClickable(context, null),
            )
        }
        else ->
            primaryLayout(
                titleSlot = { text(context.getString(R.string.chores_tile_label).layoutString) },
                mainSlot = {
                    text(
                        context.getString(R.string.watch_no_chores).layoutString,
                        typography = Typography.BODY_MEDIUM,
                        color = secondary,
                        maxLines = 2,
                    )
                },
                onClick = openClickable(context, null),
            )
    }
}

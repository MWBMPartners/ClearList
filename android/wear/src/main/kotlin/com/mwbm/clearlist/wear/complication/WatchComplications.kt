package com.mwbm.clearlist.wear.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ColorRamp
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountDownTimeReference
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.core.wear.WatchStyleColors
import com.mwbm.clearlist.wear.R
import com.mwbm.clearlist.wear.WatchActivity
import java.time.Instant

/**
 * What the four complications hold (docs/widgets/DESIGN.md §9.3), as `ComplicationData` for the primary list ([WatchState.groceryList])
 * and the next plan. A watch face draws them, so only the ring has a look of its own: its [ColorRamp] is the style's ring colour
 * (§3.3, not interpolated). Pure, so the services stay thin and the tests read the data itself.
 */
object WatchComplications {
    /** `RANGED_VALUE` and `SHORT_TEXT`: the ticked count out of the total, "5" in the ring (the count left), "5 left" in the short text. */
    fun listRing(
        context: Context,
        state: WatchState,
        type: ComplicationType,
    ): ComplicationData? {
        val list = state.groceryList ?: return noData(type)
        val left = list.uncheckedCount
        val description = context.getString(R.string.complication_left_text, left)
        val tap = open(context, list.id)
        return when (type) {
            ComplicationType.RANGED_VALUE -> {
                if (list.totalCount == 0) return noData(type)
                RangedValueComplicationData
                    .Builder(list.checkedCount.toFloat(), 0f, list.totalCount.toFloat(), contentDescription(description))
                    .setText(plain(if (left == 0) context.getString(R.string.complication_done) else left.toString()))
                    .setColorRamp(ColorRamp(intArrayOf(WatchStyleColors.ring(list.accentColorHex, state.style)), false))
                    .setTapAction(tap)
                    .build()
            }
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData
                    .Builder(
                        plain(
                            if (left ==
                                0
                            ) {
                                context.getString(R.string.complication_done)
                            } else {
                                description
                            },
                        ),
                        contentDescription(description),
                    ).setTapAction(tap)
                    .build()
            else -> null
        }
    }

    /** `LONG_TEXT`: the list's emoji and name, then the first three names joined with ", ". */
    fun nextItems(
        context: Context,
        state: WatchState,
        type: ComplicationType,
    ): ComplicationData? {
        if (type != ComplicationType.LONG_TEXT) return null
        val list = state.groceryList ?: return noData(type)
        val names =
            list.items
                .filter { !it.isChecked }
                .take(NEXT_ITEMS)
                .map { it.name }
        val text = if (names.isEmpty()) context.getString(R.string.watch_all_done) else names.joinToString(", ")
        return LongTextComplicationData
            .Builder(plain(text), contentDescription("${list.name}: $text"))
            .setTitle(plain("${list.emoji} ${list.name}".trim()))
            .setTapAction(open(context, list.id))
            .build()
    }

    /**
     * `LONG_TEXT`: "Leave in", a countdown to `leaveBy` and " · {plan}" (to the start when the plan has no leave time);
     * `SHORT_TEXT`: the countdown alone. [now] picks the first plan that hasn't started.
     */
    fun nextStop(
        context: Context,
        state: WatchState,
        type: ComplicationType,
        now: Instant = Instant.now(),
    ): ComplicationData? {
        if (type != ComplicationType.LONG_TEXT && type != ComplicationType.SHORT_TEXT) return null
        val plan = state.nowNext.firstOrNull { it.start > now } ?: return noData(type)
        val target = plan.leaveBy?.takeIf { it > now } ?: plan.start
        val countdown = TimeDifferenceStyle.SHORT_SINGLE_UNIT
        val title = if (target == plan.leaveBy) context.getString(R.string.watch_leave_in) else plan.caption
        return when (type) {
            ComplicationType.LONG_TEXT ->
                LongTextComplicationData
                    .Builder(
                        TimeDifferenceComplicationText
                            .Builder(countdown, CountDownTimeReference(target))
                            .setText("^1 · ${plan.planName}")
                            .build(),
                        contentDescription("$title ${plan.planName}"),
                    ).setTitle(plain(title))
                    .setTapAction(open(context, null))
                    .build()
            else ->
                ShortTextComplicationData
                    .Builder(
                        TimeDifferenceComplicationText.Builder(countdown, CountDownTimeReference(target)).build(),
                        contentDescription("$title ${plan.planName}"),
                    ).setTapAction(open(context, null))
                    .build()
        }
    }

    /** `SHORT_TEXT`: the left count, with the list's emoji as its title; it suits corner slots. */
    fun count(
        context: Context,
        state: WatchState,
        type: ComplicationType,
    ): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) return null
        val list = state.groceryList ?: return noData(type)
        val left = list.uncheckedCount
        return ShortTextComplicationData
            .Builder(plain(left.toString()), contentDescription(context.getString(R.string.complication_left_text, left)))
            .setTitle(plain(list.emoji))
            .setTapAction(open(context, list.id))
            .build()
    }

    /** What a face's editor previews: a list with 5 of 8 left in the style. */
    fun preview(
        context: Context,
        type: ComplicationType,
        which: Kind,
    ): ComplicationData? {
        val list =
            WatchListSnapshot(
                "preview",
                "Groceries",
                "🛒",
                "#34C759",
                true,
                items = SAMPLE_ITEMS,
                accountScope = "preview",
                isReadOnly = false,
            )
        val state = WatchState(lists = listOf(list), groceryListId = "preview")
        return when (which) {
            Kind.RING -> listRing(context, state, type)
            Kind.ITEMS -> nextItems(context, state, type)
            Kind.COUNT -> count(context, state, type)
            Kind.STOP -> null
        }
    }

    enum class Kind { RING, ITEMS, STOP, COUNT }

    private val SAMPLE_ITEMS =
        listOf("Milk", "Eggs", "Broccoli", "Cheddar", "Sourdough", "Pasta", "Tomatoes", "Juice").mapIndexed { i, name ->
            com.mwbm.clearlist.core.wear
                .WatchItemSnapshot("$i", name, "", 1.0, "each", isChecked = i in setOf(1, 4, 6))
        }

    private fun plain(text: String): ComplicationText = PlainComplicationText.Builder(text).build()

    private fun contentDescription(text: String): ComplicationText = plain(text)

    private fun noData(type: ComplicationType): ComplicationData? = NoDataComplicationData().takeIf { type != ComplicationType.NO_DATA }

    /** A tap opens the watch app on [listId] (Home without one). */
    private fun open(
        context: Context,
        listId: String?,
    ): PendingIntent {
        val intent =
            Intent()
                .setComponent(ComponentName(context.packageName, WatchActivity::class.java.name))
                .apply { listId?.let { putExtra(WatchActivity.EXTRA_LIST_ID, it) } }
        return PendingIntent.getActivity(
            context,
            listId.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** As many names as a long-text complication has room for. */
    const val NEXT_ITEMS: Int = 3

    /** Asks the faces to ask again (W40: by push, when the lists change; the services say `UPDATE_PERIOD_SECONDS` 0). */
    fun requestUpdates(context: Context) {
        listOf(
            ListRingComplicationService::class.java,
            NextItemsComplicationService::class.java,
            NextStopComplicationService::class.java,
            CountComplicationService::class.java,
        ).forEach { service ->
            ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, service)).requestUpdateAll()
        }
    }
}

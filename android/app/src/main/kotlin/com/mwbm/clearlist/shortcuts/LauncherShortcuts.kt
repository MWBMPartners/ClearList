package com.mwbm.clearlist.shortcuts

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.mwbm.clearlist.MainActivity
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppIntent
import com.mwbm.clearlist.core.data.AppShortcuts
import com.mwbm.clearlist.core.data.ScopedWidgetData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The launcher's shortcuts as AI & Automation allows them (M13c; iOS's App Shortcuts, AppIntentsShortcutsProvider.swift).
 * Start Shopping is static (xml/shortcuts.xml). Read Grocery List, Grocery Count and Grocery Spending ([AppShortcuts.DYNAMIC])
 * are published while their intents may run, in iOS's order; when one may not (AI & Automation off, or Read Lists or
 * Read Spending & Analytics off), it leaves the launcher and a copy pinned to the home screen is greyed out, showing
 * iOS's refusal when tapped, until it's allowed again. Each shortcut opens its intent's link in the app's Activity.
 */
class LauncherShortcuts(
    private val context: Context,
    private val ai: AiSettings,
    /** Where the launcher is told (each call is a binder call to the system). */
    private val io: CoroutineDispatcher,
    /** Whether ClearList V2 is on: "Ask ClearList" is published only then. */
    private val v2: Flow<Boolean> = flowOf(false),
) {
    /**
     * Follows AI & Automation from now on, and with ClearList V2 on, the pinned lists: "Show today" and "Open a list"
     * (iOS `ShowTodayIntent` and `OpenNamedListIntent`), which only open the app where asked.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun follow(
        scope: CoroutineScope,
        lists: Flow<ScopedWidgetData> = emptyFlow(),
    ) {
        val pinned =
            v2.distinctUntilChanged().flatMapLatest { on ->
                if (!on) {
                    flowOf(null)
                } else {
                    lists.map { scoped ->
                        scoped.data.lists
                            .filter { it.isPinned }
                            .take(PINNED_LISTS)
                            .map { it.id to it.name }
                    }
                }
            }
        scope.launch {
            combine(AppShortcuts.refusals(ai), pinned.distinctUntilChanged(), ::Pair).collect { (refusals, shown) ->
                withContext(io) { publish(refusals, shown) }
            }
        }
    }

    /** Publishes the shortcuts allowed and turns off the others, given each one's refusal (null while it's allowed). */
    fun publish(
        refusals: Map<AppIntent, String?>,
        /** The pinned lists' ids and names with V2 on; null with it off, when "Ask ClearList" goes too. */
        pinned: List<Pair<String, String>>? = null,
    ) {
        val allowed = AppShortcuts.DYNAMIC.filter { refusals[it] == null }
        val today =
            listOfNotNull(
                pinned?.let {
                    link(TODAY_ID, context.getString(R.string.shortcut_show_today), "clearlist://today", 0)
                },
            )
        val opens =
            pinned.orEmpty().mapIndexed { index, (id, name) ->
                val rank = today.size + allowed.size + index
                link(LIST_PREFIX + id, name, "clearlist://list?id=$id", rank)
            }
        val shortcuts =
            today + allowed.mapIndexed { rank, intent -> shortcut(intent, today.size + rank) } + opens +
                listOfNotNull(pinned?.let { askShortcut(today.size + allowed.size + opens.size) })
        // A pinned copy turned off before comes back first: a disabled shortcut isn't published again.
        if (shortcuts.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, shortcuts)
        // Android limits how often an app in the background may set them, and the app starts in the background for an
        // alarm or a push: they're set only when they change.
        val published = ShortcutManagerCompat.getDynamicShortcuts(context).sortedBy { it.rank }.map { it.id }
        val wanted = shortcuts.map { it.id }
        val renamed =
            ShortcutManagerCompat.getDynamicShortcuts(context).any { old ->
                shortcuts.any { it.id == old.id && it.shortLabel.toString() != old.shortLabel.toString() }
            }
        if (published != wanted || renamed) ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        // A list that left (unpinned, signed out, V2 off) takes its pinned copy's name with it.
        val gone = published.filter { (it == TODAY_ID || it.startsWith(LIST_PREFIX)) && it !in wanted }
        if (gone.isNotEmpty()) {
            ShortcutManagerCompat.disableShortcuts(context, gone, context.getString(R.string.shortcut_gone))
        }
        // A pinned "Ask ClearList" is greyed out while V2 is off.
        if (pinned == null &&
            ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED).any { it.id == ASK_ID }
        ) {
            ShortcutManagerCompat.disableShortcuts(context, listOf(ASK_ID), context.getString(R.string.shortcut_ask_off))
        }
        refusals.entries
            .filter { it.value != null }
            .groupBy({ it.value!! }, { it.key.id })
            .forEach { (refusal, ids) -> ShortcutManagerCompat.disableShortcuts(context, ids, refusal) }
    }

    private fun link(
        id: String,
        label: String,
        uri: String,
        rank: Int,
    ): ShortcutInfoCompat =
        ShortcutInfoCompat
            .Builder(context, id)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_read_grocery_list))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(uri), context, MainActivity::class.java))
            .setRank(rank)
            .build()

    /** A shortcut or App Action ran [intent]: the launcher ranks the shortcut for it. */
    fun reportUsed(intent: AppIntent) {
        ShortcutManagerCompat.reportShortcutUsed(context, intent.id)
    }

    private fun shortcut(
        intent: AppIntent,
        rank: Int,
    ): ShortcutInfoCompat {
        val look = LOOKS.getValue(intent)
        return ShortcutInfoCompat
            .Builder(context, intent.id)
            .setShortLabel(context.getString(look.shortLabel))
            .setLongLabel(context.getString(look.longLabel))
            .setIcon(IconCompat.createWithResource(context, look.icon))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(intent.link()), context, MainActivity::class.java))
            .setRank(rank)
            .build()
    }

    /** Opens Ask with an empty field; it never sends. */
    private fun askShortcut(rank: Int): ShortcutInfoCompat =
        ShortcutInfoCompat
            .Builder(context, ASK_ID)
            .setShortLabel(context.getString(R.string.shortcut_ask))
            .setLongLabel(context.getString(R.string.shortcut_ask))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_ask))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://ask"), context, MainActivity::class.java))
            .setRank(rank)
            .build()

    /** A shortcut's labels (iOS's short title and the intent's title) and icon (iOS's symbol). */
    class Look(
        @param:StringRes val shortLabel: Int,
        @param:StringRes val longLabel: Int,
        @param:DrawableRes val icon: Int,
    )

    companion object {
        const val ASK_ID: String = "ask_clearlist"
        const val TODAY_ID = "ShowToday"
        const val LIST_PREFIX = "list:"
        private const val PINNED_LISTS = 2

        val LOOKS: Map<AppIntent, Look> =
            mapOf(
                AppIntent.START_SHOPPING to
                    Look(
                        R.string.shortcut_start_shopping_short,
                        R.string.shortcut_start_shopping_long,
                        R.drawable.ic_shortcut_start_shopping,
                    ),
                AppIntent.READ_GROCERY_LIST to
                    Look(
                        R.string.shortcut_read_grocery_list_short,
                        R.string.shortcut_read_grocery_list_long,
                        R.drawable.ic_shortcut_read_grocery_list,
                    ),
                AppIntent.GROCERY_COUNT to
                    Look(R.string.shortcut_grocery_count_short, R.string.shortcut_grocery_count_long, R.drawable.ic_shortcut_grocery_count),
                AppIntent.GROCERY_SPENDING to
                    Look(
                        R.string.shortcut_grocery_spending_short,
                        R.string.shortcut_grocery_spending_long,
                        R.drawable.ic_shortcut_grocery_spending,
                    ),
            )
    }
}

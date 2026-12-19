package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.ClearList
import java.util.Locale
import java.util.UUID

/**
 * The start of solo shopping's notification (iOS `ShoppingActivityService.start(for:)`): the list as it is now, with
 * [totalItems] on it (iOS `list.countedCount`, ServicesShoppingActivityService.swift:105-106: crossed-out items aren't part of
 * the trip; the rows shopping shows then count instead, [ShoppingLiveState.totalItems]).
 */
public fun ShoppingLiveStart.Companion.solo(
    list: ClearList,
    totalItems: Int,
): ShoppingLiveStart =
    ShoppingLiveStart(
        listId = list.id.toString().uppercase(),
        listName = list.name,
        listEmoji = list.emoji,
        totalItems = totalItems,
        accentColorHex = list.accentColorHex,
        mode = ShoppingMode.SOLO,
        sharedListIds = if (list.isSharedRemotely && !list.isSharedViewer) listOf(list.id.toString().lowercase()) else emptyList(),
    )

/** The start of combined shopping's notification (iOS `startCombined`): the session's name, emoji, size and colour. */
public fun ShoppingLiveStart.Companion.combined(
    session: CombinedShoppingSession,
    snapshot: ShoppingSnapshot,
): ShoppingLiveStart =
    ShoppingLiveStart(
        // iOS gives a combined activity an id of its own: it's no one list.
        listId = UUID.randomUUID().toString().uppercase(),
        listName = session.displayName(snapshot),
        listEmoji = session.displayEmoji(snapshot),
        totalItems = session.totalCount(snapshot),
        accentColorHex = session.accentColorHex(snapshot),
        mode = ShoppingMode.COMBINED,
        sharedListIds = session.sourceLists(snapshot).filter { it.isSharedRemotely }.map { it.id.toString().lowercase() },
    )

/** A receipt scan's notification (iOS `startReceiptScan`), named by [scanId]. */
public fun ShoppingLiveStart.Companion.receiptScan(scanId: String): ShoppingLiveStart =
    ShoppingLiveStart(
        listId = scanId,
        listName = "Scanning Receipt",
        listEmoji = "🧾",
        totalItems = 0,
        accentColorHex = "#007AFF",
        mode = ShoppingMode.RECEIPT_SCAN,
    )

/**
 * What the ongoing shopping notification says (iOS `ShoppingLockScreenView` and the Dynamic Island,
 * ShoppingActivityWidget.swift): shopping leads with the next item to pick up ("Next: Mango"), then "3 of 12 items ·
 * 🍎 Produce", "Aisle 1/5" and the basket's "~£8.40"; its status-bar chip has the count (iOS's compact count) or
 * "Done"; up to three rows of the current aisle can be ticked from it, as from iOS's expanded island. A receipt scan
 * reads "Scanning Receipt", the shop's name or "Detecting items…", and "N items found".
 */
public data class ShoppingNotice(
    /** The small line above (iOS's secondary 12 pt line): "Shopping · Groceries", "Combined Shopping · …". */
    val header: String,
    /** The main line: "Next: Mango", "All collected", the list's name; a scan's shop or "Detecting items…". */
    val headline: String,
    /** "3 of 12 items · 🍎 Produce" ("1 of 1 item"); "N items found" ("1 item found") while scanning, null before any is counted. */
    val detail: String?,
    /** "Aisle 1/5 · ~£8.40", whichever iOS shows; null for neither. */
    val extra: String?,
    /** In iOS's ring: the next item's emoji, ✅ once all is collected, else the list's (🧾 while scanning). */
    val emoji: String,
    /** The list's colour, for the ring and the bar. */
    val accentColorHex: String,
    /** The status-bar chip (iOS's compact trailing): "3/12", "Done", or a scan's item count. */
    val chip: String,
    val progress: Int,
    val progressMax: Int,
    /** A scan has no end to measure against (iOS draws its bar without progress). */
    val indeterminate: Boolean,
    /** The rows it can tick (iOS's expanded island: up to three, the next one highlighted). */
    val rows: List<Row>,
    /** What TalkBack says for it (iOS's headline label). */
    val accessibilityLabel: String,
    /**
     * The notification's title (docs/widgets/DESIGN.md §6.6): "🛒 Groceries · 9 left" for shopping (OWNER REVIEW); a scan keeps its
     * [headline].
     */
    val title: String = headline,
    /** The notification's text: "Next: Mango" for shopping, a scan's [detail]. */
    val text: String? = detail,
    /** The line beside the app's name: shopping's "1 of 4 items · 🍎 Produce", a scan's [header]. */
    val subText: String? = header,
) {
    /** One tappable row: a tap ticks it, or unticks it once collected (iOS `ToggleItemIntent` with `!isChecked`). */
    public data class Row(
        val item: LiveItem,
        val isNext: Boolean,
    ) {
        /**
         * "○ 🥭 Mango", "✓ 🍌 Bananas": iOS draws `circle` or `checkmark.circle.fill`, the emoji and the name; a row this person can't
         * tick is a bullet ("• 🥭 Mango") and no action.
         */
        public val label: String
            get() {
                val mark =
                    when {
                        !item.isTickable -> "•"
                        item.isChecked -> "✓"
                        else -> "○"
                    }
                return listOf(mark, item.emoji.trim(), item.name).filter { it.isNotEmpty() }.joinToString(" ")
            }
    }

    public companion object {
        /** The rows the expanded island shows at most (iOS `islandRows(limit: 3)`). */
        public const val ROWS: Int = 3

        /**
         * The notification for [start] in [state]. The basket's estimate is in [currencyCode] (Settings ▸ Currency),
         * written for [locale].
         */
        public fun of(
            start: ShoppingLiveStart,
            state: ShoppingLiveState,
            currencyCode: String,
            locale: Locale = Locale.getDefault(),
        ): ShoppingNotice =
            if (start.mode ==
                ShoppingMode.RECEIPT_SCAN
            ) {
                scan(start, state)
            } else {
                shopping(start, state, currencyCode, locale)
            }

        private fun shopping(
            start: ShoppingLiveStart,
            state: ShoppingLiveState,
            currencyCode: String,
            locale: Locale,
        ): ShoppingNotice {
            val shown = ShoppingPresentation(start, state)
            val kind = if (start.mode == ShoppingMode.COMBINED) "Combined Shopping" else "Shopping"
            val next = state.nextItemIndex
            val aisles = state.aisleProgress?.let { done -> state.totalAisles?.let { "Aisle $done/$it" } }
            val estimate = state.estimatedTotal?.takeIf { it > 0 }?.let { "~" + CurrencyFormat.asCurrency(it, currencyCode, locale) }
            return ShoppingNotice(
                header = "$kind · ${start.listName}",
                headline = shown.headline,
                detail = "${shown.collected} of ${shown.total} ${itemWord(shown.total)}" + state.currentAisle?.let { " · $it" }.orEmpty(),
                extra = listOfNotNull(aisles, estimate).joinToString(" · ").ifEmpty { null },
                emoji = shown.emoji,
                accentColorHex = start.accentColorHex,
                chip =
                    when {
                        shown.nextItem == null && shown.isComplete -> "Done"
                        else -> shown.countText
                    },
                progress = shown.collected,
                progressMax = shown.total,
                indeterminate = false,
                rows = state.islandRows(ROWS).map { (index, item) -> Row(item, isNext = index == next) },
                accessibilityLabel = shown.accessibilityLabel,
                title = "${start.listEmoji.trim()} ${start.listName}".trim() + " · " + leftText(shown),
                text = shown.headline,
                subText = "${shown.collected} of ${shown.total} ${itemWord(shown.total)}" + state.currentAisle?.let { " · $it" }.orEmpty(),
            )
        }

        private fun scan(
            start: ShoppingLiveStart,
            state: ShoppingLiveState,
        ): ShoppingNotice {
            val found = state.scanItemsFound
            return ShoppingNotice(
                header = start.listName,
                headline = state.scanStoreName ?: "Detecting items…",
                detail = found?.let { "$it ${itemWord(it)} found" },
                extra = null,
                emoji = start.listEmoji,
                accentColorHex = start.accentColorHex,
                chip = "${found ?: 0}",
                progress = 0,
                progressMax = 0,
                indeterminate = true,
                rows = emptyList(),
                accessibilityLabel =
                    listOfNotNull(start.listName, state.scanStoreName ?: "Detecting items…", found?.let { "$it ${itemWord(it)} found" })
                        .joinToString(", "),
            )
        }

        /** "9 left", or "Done" once everything is collected (OWNER REVIEW). */
        private fun leftText(shown: ShoppingPresentation): String =
            if (shown.isComplete) "Done" else "${shown.total - shown.collected} left"

        /** The noun agrees with [count], as iOS's `^[\(n) item](inflect: true)` does ("1 item", "2 items"). */
        private fun itemWord(count: Int): String = if (count == 1) "item" else "items"
    }
}

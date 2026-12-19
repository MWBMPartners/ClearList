package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.featureslogic.receiptScan
import com.mwbm.clearlist.core.sync.ListAlerts
import java.util.UUID

/**
 * Where the shopping notification is drawn (the platform's, `:core:platform`): one notice for a shopping trip and one
 * for a receipt scan, as iOS keeps a trip's Live Activity and a scan's apart.
 */
public interface ShoppingNotices {
    public enum class Kind { SHOPPING, RECEIPT_SCAN }

    /** What one notice shows: [start] and [state] as iOS's activity holds them, for [accountScope]'s lists. */
    public data class Notice(
        val start: ShoppingLiveStart,
        val state: ShoppingLiveState,
        val accountScope: String,
        /** A trip's last state after Done: shown for [LINGER_MILLIS], then gone (iOS `.after(5 s)`). */
        val ending: Boolean = false,
    ) {
        val kind: Kind get() = if (start.mode == ShoppingMode.RECEIPT_SCAN) Kind.RECEIPT_SCAN else Kind.SHOPPING
    }

    /** Whether one can show now (iOS `ActivityAuthorizationInfo().areActivitiesEnabled`): the app may post it. */
    public fun isEnabled(): Boolean

    /** Shows [notice], replacing its kind's notice on show. */
    public fun show(notice: Notice)

    /** Takes [kind]'s notice away at once. */
    public fun dismiss(kind: Kind)

    /** The trip's notice on show now and still live (not [Notice.ending]), an earlier process's too; null without one. */
    public fun shownShopping(): Notice?

    public companion object {
        /** How long a trip's notice stays after Done (iOS `ActivityUIDismissalPolicy.after(Date() + 5)`). */
        public const val LINGER_MILLIS: Long = 5_000
    }
}

/**
 * The ongoing notification of a shopping trip or a receipt scan (iOS `ShoppingActivityService`,
 * ServicesShoppingActivityService.swift; PLAN §6.3: a Live Activity becomes an ongoing notification, an Android 16 Live
 * Update where it can be). Shopping starts it on show, updates it as items are collected and ends it at Done (its last
 * state stays five seconds) or at once when shopping closes; a receipt scan has its own, which only the scan that
 * started it can update or end. A tap on one of its rows while no trip runs in this process (the app was started
 * just to take it) shows on it at once, as no shopping screen will. Use from the main thread.
 */
public class ShoppingActivityService(
    private val notices: ShoppingNotices,
    /**
     * Where a trip on shared lists registers this device for other members' counts (docs/widgets/DESIGN.md W28, W30, API_CONTRACT
     * §3.4a); null in a build without push.
     */
    private val alerts: ListAlerts? = null,
    /** The account whose lists the notice's taps reach (iOS `AppGroupService.activeAccountScope()`). */
    private val accountScope: () -> String,
) {
    /** The trip shown now (iOS `shoppingActivityID`); null when none, or once it has ended. */
    private var shopping: ShoppingLiveStart? = null

    /** The scan whose notice is shown, by the token its scanner was given (iOS `receiptScan`). */
    private var receiptScan: ShoppingLiveStart? = null

    private var endedStale = false

    /** This trip's shared lists were registered for remote counts, and not yet ended. */
    private var liveRegistered = false

    /** A trip's notice is live in this process. */
    public val isShopping: Boolean get() = shopping != null

    // Shopping

    /**
     * Shopping mode showed (iOS `start(for:)` / `startCombined`, then the first `update`): any other trip's notice gives
     * way to this one; a receipt scan in progress keeps its own. Nothing when the app may not post.
     */
    public fun start(
        start: ShoppingLiveStart,
        state: ShoppingLiveState,
    ) {
        if (!notices.isEnabled()) return
        notices.dismiss(ShoppingNotices.Kind.SHOPPING)
        shopping = start
        notices.show(ShoppingNotices.Notice(start, state, accountScope()))
        registerLive(start)
    }

    /** Tells the server which shared lists this notice shows (iOS `pushTokenUpdates`' register); the lists' ids only. */
    private fun registerLive(start: ShoppingLiveStart) {
        val ids = start.sharedListIds.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
        if (ids.isEmpty()) {
            endLive()
            return
        }
        alerts?.liveStarted(ids)
        liveRegistered = alerts != null
    }

    private fun endLive() {
        if (!liveRegistered) return
        liveRegistered = false
        alerts?.liveEnded()
    }

    /**
     * A `live` push (PUSH_E2E.md section 3.9) brought another member's counts: the notice on show for those lists says [checked] of
     * [total], with the names it already has. Nothing when no trip's notice shows, or it is for other lists. Never posts anything.
     */
    public fun remoteCounts(
        checked: Int,
        total: Int,
        listIds: List<UUID>,
    ) {
        val shown = notices.shownShopping() ?: return
        val mine = shown.start.sharedListIds
        if (mine.isEmpty() || listIds.none { it.toString().lowercase() in mine }) return
        val count = checked.coerceIn(0, maxOf(total, 0))
        if (shown.state.checkedCount == count && shown.state.totalItems == total) return
        notices.show(shown.copy(state = shown.state.copy(checkedCount = count, totalItems = total)))
    }

    /**
     * A `live` push brought only counts, so the rows the notice shows (and its "Next: X") are the device's own and may name an item
     * someone else has just ticked. Once list [listId] has been pulled, the shown rows of that list follow it: [checked] holds
     * the items it has now, by id (lowercase or not), with whether each is ticked. A row ticked meanwhile is ticked here and the
     * next item moves on; a row whose item is gone is dropped. The counts stay the push's. Nothing when no trip's notice shows,
     * it is for other lists, or no row changes. While a shopping screen runs, its own update follows the same list and wins.
     */
    public fun listPulled(
        listId: UUID,
        checked: Map<String, Boolean>,
    ) {
        val shown = notices.shownShopping() ?: return
        val mine = listId.toString().lowercase()
        if (mine !in shown.start.sharedListIds) return
        val rows = shown.state.currentAisleItems ?: return
        val now = checked.mapKeys { it.key.lowercase() }
        val followed =
            rows.mapNotNull { row ->
                if (!row.listId.equals(mine, ignoreCase = true)) return@mapNotNull row
                val isChecked = now[row.id.lowercase()] ?: return@mapNotNull null
                if (isChecked == row.isChecked) row else row.copy(isChecked = isChecked)
            }
        if (followed == rows) return
        notices.show(shown.copy(state = shown.state.copy(currentAisleItems = followed)))
    }

    /** The trip moved on (iOS `update`): only while its notice is live. */
    public fun update(state: ShoppingLiveState) {
        val start = shopping ?: return
        notices.show(ShoppingNotices.Notice(start, state, accountScope()))
    }

    /**
     * The app's style changed (iOS `restyle()`, docs/widgets/DESIGN.md §6.6): the trip's notice on show is drawn again with its own
     * content, in the new style. A receipt scan's notice and one already ending are left as they are.
     */
    public fun restyle() {
        val shown = notices.shownShopping() ?: return
        notices.show(shown)
    }

    /** Done Shopping (iOS `end(checkedCount:total:)`): the last count shows for five seconds, then the notice goes. */
    public fun end(
        checkedCount: Int,
        total: Int,
    ) {
        val start = shopping ?: return
        shopping = null
        endLive()
        notices.show(
            ShoppingNotices.Notice(
                start,
                ShoppingLiveState(checkedCount = checkedCount, totalItems = total),
                accountScope(),
                ending = true,
            ),
        )
    }

    /**
     * Shopping closed without Done, the account is changing, or an earlier process's notices are stale (iOS `endAll`):
     * every notice goes at once, a receipt scan's too.
     */
    public fun endAll() {
        shopping = null
        receiptScan = null
        endLive()
        notices.dismiss(ShoppingNotices.Kind.SHOPPING)
        notices.dismiss(ShoppingNotices.Kind.RECEIPT_SCAN)
    }

    /**
     * The first time this process comes to the foreground (iOS `endStaleLiveActivitiesOnce`): a notice an earlier
     * process left will never be updated or ended, so it goes. Not at launch: a tap on the notice can start the app in
     * the background to take it.
     */
    public fun endStaleOnce() {
        if (endedStale) return
        endedStale = true
        endAll()
    }

    // Receipt scan

    /**
     * A scan began reading a photo (iOS `startReceiptScan`): an earlier scan's notice goes, a trip's stays. Returns this
     * scan's token, for [updateReceiptScan] and [endReceiptScan], so a scan that finishes after a newer one started
     * can't touch the newer one's notice.
     */
    public fun startReceiptScan(): String {
        val scanId = UUID.randomUUID().toString().uppercase()
        notices.dismiss(ShoppingNotices.Kind.RECEIPT_SCAN)
        receiptScan = null
        if (!notices.isEnabled()) return scanId
        val start = ShoppingLiveStart.receiptScan(scanId)
        receiptScan = start
        notices.show(ShoppingNotices.Notice(start, ShoppingLiveState(checkedCount = 0, scanItemsFound = 0), accountScope()))
        return scanId
    }

    /** What the scan read (iOS `updateReceiptScan`), on its own notice only; with [scanId], only while that scan owns it. */
    public fun updateReceiptScan(
        itemsFound: Int,
        storeName: String?,
        scanId: String? = null,
    ) {
        val start = receiptScan?.takeIf { scanId == null || scanId == it.listId } ?: return
        val state = ShoppingLiveState(checkedCount = 0, scanItemsFound = itemsFound, scanStoreName = storeName)
        notices.show(ShoppingNotices.Notice(start, state, accountScope()))
    }

    /** The scan is over (iOS `endReceiptScan`): its notice goes, never a trip's; with [scanId], only that scan's. */
    public fun endReceiptScan(scanId: String? = null) {
        receiptScan?.takeIf { scanId == null || scanId == it.listId } ?: return
        receiptScan = null
        notices.dismiss(ShoppingNotices.Kind.RECEIPT_SCAN)
    }

    // Taps

    /**
     * A row of the notice was tapped and the item [checked] (or not) on list [listId] (iOS `reflectTap`). With a trip
     * running here its screen redraws the notice; without one, the notice on show takes the tap itself: a shown row
     * flips and the count follows (iOS `ContentState.reflectingTap`).
     */
    public fun reflectTap(
        listId: String,
        itemId: String,
        checked: Boolean,
    ) {
        if (shopping != null) return
        val shown = notices.shownShopping() ?: return
        val state =
            shown.state.reflectingTap(
                itemId = itemId,
                listId = listId,
                checked = checked,
                total = shown.state.totalItems ?: shown.start.totalItems,
                countsUnshownItem = shown.start.mode == ShoppingMode.SOLO && shown.start.listId == listId,
            ) ?: return
        notices.show(shown.copy(state = state))
    }
}

package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.BillSyncError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.UUID

// Where a refused bill change is explained (holiday plan M7, docs/plans/designs/M7-bills.md §5.5 item 7). The outbox's refusals
// arrive in `SharedBills.lastError`; every bill screen that can cause one shows it, and clears it once shown so it isn't shown
// again later. iOS: ViewsBillRefusals.swift.

/** Whether this refusal is about the screen's list (and its bill, when the screen has one); iOS `concerns(listID:billID:)`, :13-17. */
public fun BillSyncError.concerns(
    listId: UUID?,
    billId: UUID?,
): Boolean {
    if (listId == null || this.listId != listId) return false
    val mine = this.billId
    if (billId == null || mine == null) return true
    return mine == billId
}

/**
 * Hands this list's (and bill's, when given) refusals to [show], then clears them. [enabled] false leaves them for a screen on
 * top that shows them (iOS `billRefusals(listID:billID:enabled:show:)`, :19-34). Runs until cancelled.
 */
public suspend fun BillEnvironment.collectRefusals(
    listId: UUID?,
    billId: UUID?,
    enabled: Flow<Boolean>,
    show: (String) -> Unit,
) {
    combine(refusals, enabled) { error, on -> error.takeIf { on } }.collect { error ->
        if (error != null && error.concerns(listId, billId)) {
            show(error.message)
            clearRefusal(error)
        }
    }
}

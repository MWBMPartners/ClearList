package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** The bills a list's screen reads, scripted: what the list has, whether bills can be made, what was dismissed. */
class FakeListBills : ListBillsSource {
    val bills = MutableStateFlow<List<BillSnapshot>>(emptyList())
    val creatable = MutableStateFlow(true)
    val dismissedIds = MutableStateFlow<Set<UUID>>(emptySet())
    val openId = MutableStateFlow("")
    val sharedBills = mutableMapOf<UUID, BillSnapshot>()
    var cleared = 0
    val opened = mutableListOf<UUID>()

    override fun open(listId: UUID) {
        opened += listId
    }

    override fun bills(
        listId: UUID,
        shared: Boolean,
    ): Flow<List<BillSnapshot>> = bills

    override fun canCreate(
        listId: UUID,
        shared: Boolean,
    ): Flow<Boolean> = creatable

    override var myUserId: String? = "me-id"
    override val dismissed: Flow<Set<UUID>> get() = dismissedIds

    override suspend fun dismiss(bill: UUID) {
        dismissedIds.value = dismissedIds.value + bill
    }

    override val openBillId: Flow<String> get() = openId

    override suspend fun clearOpenBill() {
        cleared++
        openId.value = ""
    }

    override fun sharedBill(id: UUID): BillSnapshot? = sharedBills[id]
}

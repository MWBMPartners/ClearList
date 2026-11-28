package com.mwbm.clearlist.feature.analytics

import com.mwbm.clearlist.core.data.GrocerySplit
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.GrocerySplitting
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The grocery split's server rules, scripted: [lists] can take the split, and [answer] is what routing to one says. The receipts and lists
 * asked are kept. Nothing here reaches a real server.
 */
class ScriptedSplitting(
    var lists: List<ClearList> = emptyList(),
    var answer: (GrocerySplit.Receipt, ClearList) -> GrocerySplitFlow.Offer = { _, _ -> GrocerySplitFlow.Offer.Ask },
) : GrocerySplitting {
    val asked = mutableListOf<GrocerySplit.Receipt>()
    val routed = mutableListOf<ClearList>()
    val extras = MutableStateFlow<Boolean?>(true)

    override val availability: Flow<Boolean?> get() = extras

    override suspend fun offer(
        receipt: GrocerySplit.Receipt,
        target: ClearList?,
    ): GrocerySplitFlow.Offer = GrocerySplitFlow.Offer.None

    override suspend fun eligibleLists(receipt: GrocerySplit.Receipt): List<ClearList> {
        asked += receipt
        return lists
    }

    override suspend fun route(
        receipt: GrocerySplit.Receipt,
        list: ClearList,
    ): GrocerySplitFlow.Offer {
        routed += list
        return answer(receipt, list)
    }
}

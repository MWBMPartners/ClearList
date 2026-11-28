package com.mwbm.clearlist.feature.receipts

import com.mwbm.clearlist.core.data.GrocerySplit
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.GrocerySplitting
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** The grocery split offer, scripted: [answer] is what the server's rules say; every receipt and target asked is kept. */
class ScriptedSplitting(
    var answer: suspend (GrocerySplit.Receipt, ClearList?) -> GrocerySplitFlow.Offer = { _, _ -> GrocerySplitFlow.Offer.None },
) : GrocerySplitting {
    val asked = mutableListOf<Pair<GrocerySplit.Receipt, ClearList?>>()
    private val extras = MutableStateFlow<Boolean?>(true)

    override val availability: Flow<Boolean?> get() = extras

    override suspend fun offer(
        receipt: GrocerySplit.Receipt,
        target: ClearList?,
    ): GrocerySplitFlow.Offer {
        asked += receipt to target
        return answer(receipt, target)
    }

    override suspend fun eligibleLists(receipt: GrocerySplit.Receipt): List<ClearList> = emptyList()

    override suspend fun route(
        receipt: GrocerySplit.Receipt,
        list: ClearList,
    ): GrocerySplitFlow.Offer = answer(receipt, list)
}

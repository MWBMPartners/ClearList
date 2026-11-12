package com.mwbm.clearlist.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptDetail
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import com.mwbm.clearlist.core.featureslogic.ReceiptsHistory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** What the Receipts screen draws (iOS `ReceiptsHistoryView`). */
public data class ReceiptsState(
    /** False until the receipts have been read once. */
    val loaded: Boolean = false,
    /** Every receipt (the empty state shows only without any, whatever the search). */
    val all: List<Receipt> = emptyList(),
    /** The receipts the search finds, in the chosen order. */
    val shown: List<Receipt> = emptyList(),
    val query: String = "",
    val sort: ReceiptSort = ReceiptSort.DEFAULT,
    /** "This Month" over every receipt, whatever the search. */
    val month: ReceiptsHistory.MonthSummary = ReceiptsHistory.MonthSummary(0.0, 0),
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
    /** Personal bills (Split a Bill, holiday plan M7): their count shows the Bills row. */
    val billCount: Int = 0,
) {
    val isEmpty: Boolean get() = loaded && all.isEmpty()
}

/** How many personal bills there are (iOS `@Query private var personalBills: [Bill]`, ViewsReceiptsHistoryView.swift:25). */
public fun interface PersonalBillCount {
    public fun count(): Flow<Int>
}

/** [PersonalBillCount] over the personal bill store. */
public class StoredPersonalBillCount
    @Inject
    constructor(
        private val store: PersonalBillStore,
    ) : PersonalBillCount {
        override fun count(): Flow<Int> = store.observeAllBills().map { it.size }
    }

@Module
@InstallIn(SingletonComponent::class)
public interface PersonalBillCountModule {
    @Binds
    public fun personalBillCount(count: StoredPersonalBillCount): PersonalBillCount
}

/**
 * The Receipts screen pushed from Analytics (iOS `ReceiptsHistoryView`, ViewsReceiptsHistoryView.swift): every
 * receipt on the device, searched by store or line and sorted, under this month's total.
 */
@HiltViewModel
public class ReceiptsViewModel
    @Inject
    constructor(
        store: AnalyticsStore,
        settings: AppSettings,
        private val clock: Clock,
        bills: PersonalBillCount,
    ) : ViewModel() {
        private val query = MutableStateFlow("")
        private val sort = MutableStateFlow(ReceiptSort.DEFAULT)

        public val state: StateFlow<ReceiptsState> =
            combine(
                store.receipts(),
                query,
                sort,
                settings.flow(AppSetting.CURRENCY_CODE),
                bills.count(),
            ) { receipts, text, order, currency, billCount ->
                ReceiptsState(
                    billCount = billCount,
                    loaded = true,
                    all = receipts,
                    shown = ReceiptsHistory.filtered(receipts, text, order),
                    query = text,
                    sort = order,
                    month = ReceiptsHistory.monthSummary(receipts, clock.instant(), AnalyticsCalendar()),
                    currencyCode = currency,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ReceiptsState())

        /** The search field (iOS `.searchable(prompt: "Search stores or items")`). */
        public fun search(text: String) {
            query.value = text
        }

        /** The sort menu. */
        public fun sortBy(order: ReceiptSort) {
            sort.value = order
        }
    }

/** What a receipt's screen draws (iOS `ReceiptDetailView`). */
public data class ReceiptDetailState(
    /** False until the receipt has been read once. */
    val loaded: Boolean = false,
    /** The receipt as stored now; null before it's read and once it has gone. */
    val receipt: Receipt? = null,
    /** It was deleted, here or by another screen: the screen closes (iOS `dismiss()`). */
    val isGone: Boolean = false,
    /** The card the receipt earned points on, if it still exists. */
    val card: LoyaltyCard? = null,
    /** Who shopped, if they're still in the household. */
    val shopper: HouseholdMember? = null,
    /** Its purchase lines' nutrition from the cache, read once as the screen opens (iOS `.task`). */
    val nutrition: List<ReceiptDetail.ItemNutrition> = emptyList(),
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
)

/**
 * A receipt opened from the list (iOS `ReceiptDetailView`, ViewsReceiptDetailView.swift): the receipt as it is now,
 * its card and shopper, its lines' nutrition, and Delete Receipt. One per showing: it goes when the screen does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ReceiptDetailViewModel.Factory::class)
public class ReceiptDetailViewModel
    @AssistedInject
    constructor(
        @Assisted private val receiptId: UUID,
        private val store: AnalyticsStore,
        private val nutritionRepository: NutritionRepository,
        settings: AppSettings,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(receiptId: UUID): ReceiptDetailViewModel
        }

        /** A delete runs to the end even once the screen has gone. */
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private val receipt = store.receipt(receiptId)

        /**
         * The nutrition, copied out of the cache as the receipt is first shown (iOS reads it in `.task`, copying the
         * figures so a refetch can't leave it reading a deleted row); read again only if its lines change.
         */
        private val nutrition =
            receipt
                .map { it?.let(ReceiptDetail::nutritionKeys) }
                .distinctUntilChanged()
                .mapLatest { keys -> if (keys.isNullOrEmpty()) emptyMap() else nutritionRepository.cachedEntries(keys) }

        public val state: StateFlow<ReceiptDetailState> =
            combine(
                combine(receipt, nutrition, ::Pair),
                store.loyaltyCards(),
                store.householdMembers(),
                settings.flow(AppSetting.CURRENCY_CODE),
            ) { receiptAndCache, cards, members, currency ->
                val current = receiptAndCache.first
                val cache = receiptAndCache.second
                ReceiptDetailState(
                    loaded = true,
                    receipt = current,
                    isGone = current == null,
                    card = current?.let { ReceiptDetail.loyaltyCard(it, cards) },
                    shopper = current?.let { ReceiptDetail.shopper(it, members) },
                    nutrition = current?.let { ReceiptDetail.nutrition(it, cache) } ?: emptyList(),
                    currencyCode = currency,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ReceiptDetailState())

        /** "Delete Receipt", confirmed: the receipt and its lines go (no Undo, as on iOS); the screen then closes. */
        public fun delete() {
            writes.launch { store.deleteReceipt(receiptId) }
        }
    }

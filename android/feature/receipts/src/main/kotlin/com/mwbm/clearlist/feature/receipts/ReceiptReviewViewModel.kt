package com.mwbm.clearlist.feature.receipts

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.ReceiptListCheckOff
import com.mwbm.clearlist.core.data.ReceiptSaver
import com.mwbm.clearlist.core.data.RecentMedianPrices
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewEditing
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** "Check off grocery items?" after Save Receipt: "Found [count] matching items in [listName]." */
@Immutable
public data class CheckOffPrompt(
    val count: Int,
    val listName: String,
)

/** What the review screen shows. */
@Immutable
public data class ReceiptReviewState(
    val form: ReceiptReviewForm,
    /** Why the AI read failed, when the lines came from the device's own reading. */
    val aiFallbackMessage: String? = null,
    /** Lines whose price moved 5% or more against their six-month median, by line: the move in percent. */
    val priceDeltas: Map<UUID, Double> = emptyMap(),
    /** The loyalty cards, oldest first: the Card row shows when there are any. */
    val loyaltyCards: List<LoyaltyCard> = emptyList(),
    /** The household, oldest first: the By row shows when there are two people or more. */
    val householdMembers: List<HouseholdMember> = emptyList(),
    val currencyCode: String = CurrencyFormat.DEFAULT_CODE,
    /** Save Receipt was tapped: it can't be again, nor the review cancelled (iOS `isSaving`). */
    val isSaving: Boolean = false,
    val checkOff: CheckOffPrompt? = null,
    /** Saved, and the check-off answered: the scanner closes. */
    val isFinished: Boolean = false,
)

/** The review's own state, before the stores' reads join it. */
private data class Review(
    val form: ReceiptReviewForm,
    val priceDeltas: Map<UUID, Double> = emptyMap(),
    val isSaving: Boolean = false,
    val checkOff: CheckOffPrompt? = null,
    val isFinished: Boolean = false,
)

/**
 * The receipt review screen (iOS `ReceiptReviewView`, ViewsReceiptReviewView.swift:15-707) for a receipt the scanner
 * read: every edit goes through [ReceiptReviewForm]. As it opens, each line's price is compared with its product's
 * six-month median ([RecentMedianPrices], one read for every name, iOS `loadPriceDeltas`), and the loyalty card the
 * store name suggests and the household's current user are chosen once the cards and household have been read (iOS
 * `autoSuggestLoyaltyCard`). Save Receipt stores the receipt ([ReceiptSaver]: on this device, its calories estimated
 * after) and then, when the list the scan was started from (or else the oldest permanent grocery list) has unticked
 * items a line names, asks to check them off ([ReceiptListCheckOff], ticked through [ListRepository] as a tap would,
 * so a shared list syncs). One per showing of the review.
 */
@HiltViewModel(assistedFactory = ReceiptReviewViewModel.Factory::class)
public class ReceiptReviewViewModel
    @AssistedInject
    constructor(
        @Assisted private val scanned: ScannedReceipt,
        private val saver: ReceiptSaver,
        medians: RecentMedianPrices,
        analytics: AnalyticsStore,
        lists: ListStore,
        repository: ListRepository,
        engine: SharedListSyncEngine,
        recorder: PurchaseHistoryRecorder,
        auth: AuthClient,
        settings: AppSettings,
        private val clock: Clock,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(receipt: ScannedReceipt): ReceiptReviewViewModel
        }

        private val scope: String = auth.account.value.lease.scope

        /** The device's time zone: the date picker's days are its days. */
        internal var zone: () -> ZoneId = ZoneId::systemDefault
        private val checkOffs = ReceiptListCheckOff(lists, repository, recorder, engine::rekeyedId)
        private val review = MutableStateFlow(Review(ReceiptReviewForm.of(scanned.parsed, clock.instant())))
        private val cards = MutableStateFlow<List<LoyaltyCard>>(emptyList())
        private val members = MutableStateFlow<List<HouseholdMember>>(emptyList())
        private val currency = MutableStateFlow(CurrencyFormat.DEFAULT_CODE)

        init {
            viewModelScope.launch {
                val items = review.value.form.items
                val names = items.map { it.normalizedName }.filter { it.isNotEmpty() }.toSet()
                val deltas = ReceiptReviewEditing.priceDeltas(items, medians.medians(names, clock.instant()))
                review.update { it.copy(priceDeltas = deltas) }
            }
            viewModelScope.launch {
                val firstCards = analytics.loyaltyCards().first()
                val firstMembers = analytics.householdMembers().first()
                review.update { it.copy(form = it.form.suggestingCardAndShopper(firstCards, firstMembers)) }
            }
            viewModelScope.launch { analytics.loyaltyCards().collect { cards.value = it } }
            viewModelScope.launch { analytics.householdMembers().collect { members.value = it } }
            viewModelScope.launch { settings.flow(AppSetting.CURRENCY_CODE).collect { currency.value = it } }
        }

        public val state: StateFlow<ReceiptReviewState> =
            combine(review, cards, members, currency) { current, loyalty, household, code ->
                ReceiptReviewState(
                    form = current.form,
                    aiFallbackMessage = scanned.aiFallbackMessage,
                    priceDeltas = current.priceDeltas,
                    loyaltyCards = loyalty,
                    householdMembers = household,
                    currencyCode = code,
                    isSaving = current.isSaving,
                    checkOff = current.checkOff,
                    isFinished = current.isFinished,
                )
            }.stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                ReceiptReviewState(review.value.form, scanned.aiFallbackMessage),
            )

        private fun edit(change: (ReceiptReviewForm) -> ReceiptReviewForm) {
            review.update { it.copy(form = change(it.form)) }
        }

        // Store details

        public fun setStoreName(name: String): Unit = edit { it.withStoreName(name) }

        /** A day picked: the time of day kept in the device's own time zone (the app's clock is UTC), never after now. */
        public fun setDay(day: LocalDate): Unit = edit { it.withDay(day, zone(), clock.instant()) }

        public fun setPaymentMethod(method: String): Unit = edit { it.withPaymentMethod(method) }

        public fun setLoyaltyCard(id: UUID?): Unit = edit { it.withLoyaltyCard(id) }

        public fun setHouseholdMember(id: UUID?): Unit = edit { it.withHouseholdMember(id) }

        // Lines

        public fun toggleEditing(id: UUID): Unit = edit { it.toggleEditing(id) }

        public fun rename(
            id: UUID,
            name: String,
        ): Unit = edit { it.rename(id, name) }

        public fun decrement(id: UUID): Unit = edit { it.decrement(id) }

        public fun increment(id: UUID): Unit = edit { it.increment(id) }

        public fun setUnitPriceText(
            id: UUID,
            text: String,
        ): Unit = edit { it.unitPriceTyped(id, text, Locale.getDefault()) }

        public fun setCategory(
            id: UUID,
            category: AisleCategory,
        ): Unit = edit { it.withCategory(id, category) }

        public fun verify(id: UUID): Unit = edit { it.verify(id) }

        public fun remove(id: UUID): Unit = edit { it.remove(id) }

        public fun addMissingItem(): Unit = edit { it.addMissingItem() }

        public fun markAllVerified(): Unit = edit { it.markAllVerified() }

        // Totals

        public fun setSubtotalText(text: String): Unit = edit { it.withSubtotalText(text) }

        public fun setTaxText(text: String): Unit = edit { it.withTaxText(text) }

        public fun setTotalText(text: String): Unit = edit { it.withTotalText(text) }

        public fun addDifference(): Unit = edit { it.addDifference(Locale.getDefault()) }

        // Saving

        /**
         * Save Receipt (iOS `saveReceipt`): once only. The receipt is stored with the household's current user when
         * nobody was chosen; then the check-off is offered, or, with nothing to tick, the review closes.
         */
        public fun save() {
            val current = review.value
            if (current.isSaving || current.isFinished) return
            review.update { it.copy(isSaving = true) }
            viewModelScope.launch {
                val form = current.form
                val me = members.value.firstOrNull { it.isCurrentUser }?.id
                saver.save(form.receipt(currency.value, me, Locale.getDefault(), createdAt = clock.instant()))
                val offer = checkOffs.offer(scanned.targetListId, scope, form.receiptKeys)
                review.update {
                    if (offer == null) it.copy(isFinished = true) else it.copy(checkOff = CheckOffPrompt(offer.count, offer.listName))
                }
            }
        }

        /** "Check Off N Items": the alert goes, the matching items are ticked, and the review closes. */
        public fun checkOff() {
            val current = review.value
            if (current.checkOff == null) return
            review.update { it.copy(checkOff = null) }
            viewModelScope.launch {
                checkOffs.checkOff(scanned.targetListId, scope, current.form.receiptKeys)
                review.update { it.copy(isFinished = true) }
            }
        }

        /** "Skip": the receipt stays saved, nothing is ticked, and the review closes. */
        public fun skipCheckOff() {
            if (review.value.checkOff == null) return
            review.update { it.copy(checkOff = null, isFinished = true) }
        }
    }

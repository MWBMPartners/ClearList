package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.LoyaltyCardStore
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import com.mwbm.clearlist.core.model.LoyaltyCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/**
 * What Settings ▸ Loyalty Cards shows (iOS `LoyaltyCardsView`, ViewsLoyaltyCardsView.swift): the cards, newest first,
 * once read, and the app's currency (the Add sheet's "Points per £1" and a point's pence or cents).
 */
@Immutable
public data class LoyaltyCardsState(
    val cards: List<LoyaltyCard> = emptyList(),
    /** False until the cards have been read, so the empty state doesn't flash up before them. */
    val loaded: Boolean = false,
    val currencyCode: String = AppSetting.CURRENCY_CODE.default,
) {
    /** The card with [id], while it's still stored (a detail sheet closes once it has gone, as iOS's does). */
    public fun card(id: UUID): LoyaltyCard? = cards.firstOrNull { it.id == id }
}

/**
 * Settings ▸ Loyalty Cards' view model, for as long as the page shows: the cards follow the store (iOS's `@Query`), and
 * Save and Delete finish even if Settings closes as they're made. The Add sheet keeps its own fields, as iOS's
 * `@State` does, so typing never waits on a round trip. Analytics' Loyalty Points and the receipt review's Card picker
 * read the same cards.
 */
@HiltViewModel
public class LoyaltyCardsViewModel
    @Inject
    constructor(
        private val store: LoyaltyCardStore,
        private val settings: AppSettings,
        /** When a card is saved (iOS `LoyaltyCard(…, createdAt: .now)`). */
        private val clock: Clock,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(LoyaltyCardsState(currencyCode = settings[AppSetting.CURRENCY_CODE]))
        public val state: StateFlow<LoyaltyCardsState> = mutableState.asStateFlow()

        init {
            viewModelScope.launch { store.cards().collect { cards -> mutableState.update { it.copy(cards = cards, loaded = true) } } }
            viewModelScope.launch {
                settings.flow(AppSetting.CURRENCY_CODE).collect { code -> mutableState.update { it.copy(currencyCode = code) } }
            }
        }

        /**
         * Add Loyalty Card ▸ Save (iOS `saveCard`): the card as [form] has it, its rates read in the user's format; false,
         * and nothing stored, without a card name and a store name (iOS's Save is off then).
         */
        public fun save(form: LoyaltyCardForm): Boolean {
            if (!form.canSave) return false
            val card = form.card(Locale.getDefault(), createdAt = clock.instant())
            viewModelScope.launch { withContext(NonCancellable) { store.save(card) } }
            return true
        }

        /** A row's Delete, once confirmed: the card goes, if it's still there (iOS checks it hasn't gone meanwhile). */
        public fun delete(id: UUID) {
            viewModelScope.launch { withContext(NonCancellable) { store.delete(id) } }
        }
    }

package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.wait
import com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import java.util.UUID
import javax.inject.Inject

// How the other screens reach Balances and Add Expense (holiday plan M8, docs/plans/designs/M8-balances.md §9.2, §9.10): the sheets
// a list, a trip and the bills screen present, and the route a tapped payment alert takes. iOS: ViewsBalancesView.swift:659-715
// (`BalanceSheets`).

/** Whether the server has M8's balances: the entry points show only once it does (iOS `SharedBills.balancesAvailable == true`). */
@HiltViewModel
public class BalancesGateViewModel
    @Inject
    constructor(
        private val env: BalancesEnvironment,
    ) : ViewModel() {
        public val available: StateFlow<Boolean?> = env.balancesAvailable.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** `clearlist.openSettlementID`: a tapped alert's payment, lowercase, or "". */
        public val openSettlement: StateFlow<String> = env.openSettlementId.stateIn(viewModelScope, SharingStarted.Eagerly, "")

        /** A tapped alert's payment: waited for while its list's payments load (up to 20 s), then opened or forgotten. */
        public suspend fun route(listIds: List<UUID>): SettlementAlertRoute.Wait? {
            val stored = openSettlement.value
            if (stored.isEmpty() || listIds.isEmpty()) return null
            val outcome =
                SettlementAlertRoute.wait(stored, known = { env.knownSettlements(listIds) }, pause = {
                    try {
                        delay(SettlementAlertRoute.PAUSE_MILLIS)
                        currentCoroutineContext().isActive
                    } catch (_: CancellationException) {
                        false
                    }
                })
            // The screen went meanwhile: the key stays for the one that comes next.
            if (outcome !is SettlementAlertRoute.Wait.Cancelled) env.clearOpenSettlement()
            return outcome
        }
    }

/**
 * A trip's Balances: always the whole trip, from its root (iOS `.trip(rootID:)`); its tree is read once, then the sheet is Balances
 * over it.
 */
@Composable
public fun TripBalancesSheet(
    rootId: UUID,
    shared: Boolean,
    onDismiss: () -> Unit,
    focus: UUID? = null,
) {
    val owner = rememberBillShowing()
    val resolver = hiltViewModel<BalanceScopeViewModel>(owner, key = "balance-scope")
    val scope by produceState<BalanceScope?>(null, rootId) { value = resolver.tripScope(rootId) }
    scope?.let { BalancesSheet(it.copy(shared = it.shared || shared), onDismiss, focus) }
}

/** Reads a trip's tree for [TripBalancesSheet]. */
@HiltViewModel
public class BalanceScopeViewModel
    @Inject
    constructor(
        private val env: BalancesEnvironment,
    ) : ViewModel() {
        public suspend fun tripScope(rootId: UUID): BalanceScope = env.tripScope(rootId)
    }

/**
 * The route a tapped payment alert takes (§9.10): the screen on top reads `clearlist.openSettlementID` once its lists' payments have
 * loaded and calls [onOpen] with the payment to focus (its group's id, else its own), after clearing the key; it forgets the key
 * after 20 s; a screen that goes meanwhile keeps it for the next one.
 */
@Composable
public fun SettlementAlertEffect(
    listIds: List<UUID>,
    showing: Boolean,
    onOpen: (focus: UUID) -> Unit,
) {
    if (listIds.isEmpty()) return
    val owner = rememberBillShowing()
    val gate = hiltViewModel<BalancesGateViewModel>(owner, key = "balances-gate")
    val stored by gate.openSettlement.collectAsStateWithLifecycle()
    val open by rememberUpdatedState(onOpen)
    LaunchedEffect(stored, showing, listIds) {
        if (!showing || stored.isEmpty()) return@LaunchedEffect
        when (val outcome = gate.route(listIds)) {
            is SettlementAlertRoute.Wait.Found -> open(outcome.focus)
            else -> Unit
        }
    }
}

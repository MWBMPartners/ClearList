package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.PaymentLinks
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.SupabaseRest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §5; API_CONTRACT §1.8, §3.19; iOS ServicesPaymentLinks.swift):
// the signed-in user's own Monzo, PayPal and Revolut handles (their own `clearlist_profiles` row, PATCHed one provider at a time,
// always by the signed-in id), and co-members' handles read only through `rpc/clearlist_payment_links` for a list the user is
// on, kept in memory only (other people's details never go to disk), per root list, for 10 minutes, and forgotten on sign-out,
// account switch and when the user leaves or is removed from the list. ClearList never sees or moves money.

/** One person's handles, as their providers' rules allow (anything else is dropped; iOS `PaymentHandles`). */
public data class PaymentHandles(
    val monzo: String? = null,
    val paypal: String? = null,
    val revolut: String? = null,
) {
    public operator fun get(provider: PaymentProvider): String? =
        when (provider) {
            PaymentProvider.MONZO -> monzo
            PaymentProvider.PAYPAL -> paypal
            PaymentProvider.REVOLUT -> revolut
        }

    /** The providers set, in [PaymentProvider] order. */
    public val providers: List<PaymentProvider> get() = PaymentProvider.entries.filter { this[it] != null }
    public val isEmpty: Boolean get() = providers.isEmpty()

    public companion object {
        /** From a row's columns ([prefix] "pay_" for a profile row, "" for the RPC's), keeping only valid handles. */
        public fun from(
            row: JsonObject,
            prefix: String,
        ): PaymentHandles {
            fun handle(provider: PaymentProvider): String? = BillWire.string(row[prefix + provider.raw])?.takeIf(provider::isValid)
            return PaymentHandles(handle(PaymentProvider.MONZO), handle(PaymentProvider.PAYPAL), handle(PaymentProvider.REVOLUT))
        }
    }
}

/** Own handles and co-members' (iOS `PaymentLinksService`). */
public class PaymentLinksRepository(
    private val auth: AuthClient,
    private val rest: SupabaseRest,
    /** The balances probe's answer ([SharedBills.balancesAvailable]). */
    private val balancesAvailable: () -> Boolean?,
    private val now: () -> Instant = Instant::now,
) {
    /** The own handles' state in Settings > Payments. */
    public enum class MineState {
        Unknown,
        Loaded,

        /** The server has no M8 migration (400 `42703` / `PGRST204`): "Payment links aren't available yet." */
        Unavailable,

        /** The read failed (offline, a refusal); try again when the section shows again. */
        Failed,
    }

    /** What saving a handle did. */
    public enum class SaveResult {
        Saved,

        /** Not the provider's handle: the rule shows under the field and nothing was sent. */
        Invalid,

        /** "Couldn't save your payment link. Try again." (an empty reply, a `23514`, the network). */
        Failed,

        /** The server has no payment links yet. */
        Unavailable,
    }

    private val mineHandles = MutableStateFlow(PaymentHandles())
    private val state = MutableStateFlow(MineState.Unknown)
    private val availableState = MutableStateFlow<Boolean?>(null)

    /** Per list: when the links were read, and each member's (lowercase user id). Memory only. */
    private val cache = HashMap<UUID, Pair<Instant, Map<String, PaymentHandles>>>()

    public val mine: StateFlow<PaymentHandles> = mineHandles.asStateFlow()
    public val mineState: StateFlow<MineState> = state.asStateFlow()

    /**
     * False once the server said it has no `clearlist_payment_links` (an M7 server, 404 PGRST202): no pay buttons and no "hasn't
     * added a payment link" for the session.
     */
    public val isAvailable: StateFlow<Boolean?> = availableState.asStateFlow()

    // Your own (Settings > Payments, §5.1)

    /** Reads the signed-in user's handles. */
    public suspend fun loadMine() {
        if (!auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        val lease = auth.accountLease
        val reply = attempt { rest.fetchPaymentHandles() }
        if (reply == null || lease != auth.accountLease) {
            if (lease == auth.accountLease) state.value = MineState.Failed
            return
        }
        if (isMissingSchema(reply)) {
            state.value = MineState.Unavailable
            return
        }
        if (reply.status !in 200..299) {
            state.value = MineState.Failed
            return
        }
        mineHandles.value = BillWire.parseRows(reply.body).firstOrNull()?.let { PaymentHandles.from(it, "pay_") } ?: PaymentHandles()
        state.value = MineState.Loaded
    }

    /**
     * Saves one handle from what was typed or pasted ([PaymentLinks.normalise]): a handle, or `null` to clear it. Nothing is sent
     * for an invalid one.
     */
    public suspend fun set(
        provider: PaymentProvider,
        input: String,
    ): SaveResult {
        val value: String? =
            when (val normalised = PaymentLinks.normalise(provider, input)) {
                PaymentLinks.Normalised.Invalid -> return SaveResult.Invalid
                PaymentLinks.Normalised.Cleared -> null
                is PaymentLinks.Normalised.Handle -> normalised.handle
            }
        if (!auth.isAuthenticated || auth.hasPendingAccountDeletion) return SaveResult.Failed
        val lease = auth.accountLease
        val reply = attempt { rest.setPaymentHandle("pay_${provider.raw}", value) }
        if (reply == null || lease != auth.accountLease) return SaveResult.Failed
        if (isMissingSchema(reply)) {
            state.value = MineState.Unavailable
            return SaveResult.Unavailable
        }
        val row = if (reply.status in 200..299) BillWire.parseRows(reply.body).firstOrNull() else null
        if (row == null) return SaveResult.Failed
        mineHandles.value = PaymentHandles.from(row, "pay_")
        state.value = MineState.Loaded
        return SaveResult.Saved
    }

    // Co-members' (§5.2)

    /**
     * The handles of the members of [listId]'s tree who set one (the caller included), by lowercase user id: from memory when read
     * in the last 10 minutes, else from the RPC. Pass the scope's root list. Null when there's nothing to show: the server has no
     * balances or no RPC, the user isn't on the list, or no answer came (asked again next time).
     */
    public suspend fun links(listId: UUID): Map<String, PaymentHandles>? {
        cachedLinks(listId)?.let { return it }
        if (availableState.value == false ||
            balancesAvailable() != true ||
            !auth.isAuthenticated ||
            auth.hasPendingAccountDeletion
        ) {
            return null
        }
        val lease = auth.accountLease
        val reply = attempt { rest.fetchPaymentLinks(listId) }
        if (reply == null || lease != auth.accountLease) return null
        if (reply.status == 404 && BillWire.errorCode(reply.body) == "PGRST202") {
            availableState.value = false
            return null
        }
        if (reply.status == 403 || BillWire.errorCode(reply.body) == "42501") {
            cache[listId] = now() to emptyMap() // none for that list
            return null
        }
        if (reply.status !in 200..299) return null
        availableState.value = true
        val links = HashMap<String, PaymentHandles>()
        for (row in BillWire.parseRows(reply.body)) {
            val user = BillWire.lowerId(row["user_id"]) ?: continue
            val handles = PaymentHandles.from(row, "")
            if (!handles.isEmpty) links[user] = handles
        }
        cache[listId] = now() to links
        return links
    }

    /** The links read for [listId] in the last 10 minutes, without asking. */
    public fun cachedLinks(listId: UUID): Map<String, PaymentHandles>? {
        val (read, links) = cache[listId] ?: return null
        return if (java.time.Duration.between(read, now()) < CACHE_LIFETIME) links else null
    }

    /** Lists the user is no longer on: their members' links go. */
    public fun forget(listIds: List<UUID>) {
        for (id in listIds) cache.remove(id)
    }

    /** Sign-out, an account switch or deletion: nothing of the old account's stays. */
    public fun resetForAccountTransition() {
        cache.clear()
        mineHandles.value = PaymentHandles()
        state.value = MineState.Unknown
        availableState.value = null
    }

    /** A server without `20261107170000`: no such column (400 `42703`, or PostgREST's `PGRST204`). */
    private fun isMissingSchema(reply: HttpResponse): Boolean {
        val code = BillWire.errorCode(reply.body)
        return reply.status in 400..499 && (code == "42703" || code == "PGRST204")
    }

    private suspend fun <T> attempt(call: suspend () -> T): T? =
        try {
            call()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
        }

    public companion object {
        /** Co-members' links are kept this long (§5.2). */
        public val CACHE_LIFETIME: java.time.Duration = java.time.Duration.ofMinutes(10)
    }
}

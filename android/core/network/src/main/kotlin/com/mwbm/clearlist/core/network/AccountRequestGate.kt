package com.mwbm.clearlist.core.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Request
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/** Which account a piece of work belongs to. A new generation distinguishes signing out and back into the same account. */
public data class AccountLease(
    val scope: String,
    val generation: UUID = UUID.randomUUID(),
)

/**
 * Marks a coroutine as working for one account (iOS `AccountOperation.$lease`,
 * a task-local). Requests made inside it fail once the account changes.
 */
public class AccountOperation(
    public val lease: AccountLease,
) : AbstractCoroutineContextElement(Key) {
    public companion object Key : CoroutineContext.Key<AccountOperation>
}

/**
 * Every request checks its starting lease and the enclosing operation's lease,
 * both before it is sent and when its reply arrives, so a reply meant for
 * account A can never be applied to account B and A's work can't borrow B's
 * token (iOS `AccountRequestGate`; SYNC_SPEC §9.12). A refused request ends
 * with [CancellationException], as iOS throws `CancellationError`.
 */
public class AccountRequestGate(
    scope: String,
    private val transport: HttpTransport,
) {
    public var lease: AccountLease = AccountLease(scope)
        private set

    public fun transition(scope: String) {
        lease = AccountLease(scope)
    }

    public suspend fun validate(candidate: AccountLease) {
        check(candidate)
        currentCoroutineContext()[AccountOperation]?.let { check(it.lease) }
        currentCoroutineContext().ensureActive()
    }

    public suspend fun send(
        request: Request,
        timeout: Duration = HttpTransport.DEFAULT_TIMEOUT,
    ): HttpResponse {
        val captured = lease
        validate(captured)
        val response = transport.send(request, timeout)
        validate(captured)
        return response
    }

    private fun check(candidate: AccountLease) {
        if (candidate != lease) throw CancellationException("The account changed")
    }
}

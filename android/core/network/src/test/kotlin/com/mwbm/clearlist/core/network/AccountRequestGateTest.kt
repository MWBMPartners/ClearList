package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.time.Duration

/** Ports of iOS AccountLifecycleTests (the request-gate tests, SYNC_SPEC §9.12). */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountRequestGateTest {
    private class SuspendedTransport : HttpTransport {
        val requests = mutableListOf<Request>()
        val reply = CompletableDeferred<HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            requests += request
            return reply.await()
        }
    }

    private fun request(path: String) = Request.Builder().url("https://example.invalid/$path").build()

    @Test
    fun `suspended account A response cannot reconcile into account B`() =
        runTest {
            val transport = SuspendedTransport()
            val gate = AccountRequestGate("account-a", transport)
            var reconciled = false
            val send =
                async {
                    try {
                        gate.send(request("list"))
                        reconciled = true
                    } catch (_: CancellationException) {
                    }
                }
            runCurrent()
            gate.transition("account-b")
            transport.reply.complete(HttpResponse(200, "[]"))
            send.await()
            assertFalse(reconciled)
            assertEquals(1, transport.requests.size)
        }

    @Test
    fun `stale batch cannot send its next request with a new account's credentials`() =
        runTest {
            var requests = 0
            val gate =
                AccountRequestGate("account-a") { _, _ ->
                    requests += 1
                    HttpResponse(200, "")
                }
            val original = gate.lease
            withContext(AccountOperation(original)) {
                gate.send(request("first"))
                gate.transition("account-b")
                assertFailsWith<CancellationException> { gate.send(request("must-not-send")) }
            }
            assertEquals(1, requests)
        }

    @Test
    fun `signing out and back into the same account rejects the old refresh`() =
        runTest {
            val transport = SuspendedTransport()
            val gate = AccountRequestGate("account-a", transport)
            val old = gate.lease
            val refresh = async { runCatching { gate.send(request("refresh")) } }
            runCurrent()
            gate.transition("guest")
            gate.transition("account-a")
            transport.reply.complete(HttpResponse(200, "{}"))
            assertFailsWith<CancellationException> { refresh.await().getOrThrow() }
            assertEquals(old.scope, gate.lease.scope)
            assertNotEquals(old.generation, gate.lease.generation)
        }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * iOS `ScanAllowanceLeaseTests` (ClearlistTests/ScanAllowanceTests.swift): an allowance the server reported to a request that began under
 * another account, or an earlier sign-in of this one, is never kept; one without a balance changes nothing; the current lease's is kept
 * and offered to the signed-in account.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanAllowanceLeaseTest {
    @Test
    fun staleLeaseNeverRecordsABalance() =
        runTest {
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    { _, _ -> HttpResponse(500, "") },
                    InMemorySessionStore(SupabaseSession("jwt", "refresh", 4_102_444_800, "user-a")),
                    backgroundScope,
                )
            val allowance = ScanAllowance(auth, { error("not asked") }, backgroundScope)
            val current = auth.accountLease
            val changes = mutableListOf<ScanBalance?>()
            val watching = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { allowance.balance.collect { changes += it } }
            val recorded = { changes.size - 1 } // the first is what it held when watched
            val balance = ScanBalance(remaining = 2, perMonth = 4, resetsAt = Instant.parse("2026-12-01T00:00:00Z"))

            // A reply that started under another account, or an earlier sign-in of this one, is dropped.
            allowance.record(balance, AccountLease("another-account", current.generation))
            allowance.record(balance, AccountLease(current.scope, UUID.randomUUID()))
            assertEquals(0, recorded())
            // A reply without a balance (an older server) changes nothing.
            allowance.record(null, current)
            assertEquals(0, recorded())
            // The current lease's balance is kept.
            allowance.record(balance, current)
            assertEquals(1, recorded())
            // ...and offered only to a signed-in account of that scope.
            assertEquals(balance, allowance.current)
            // Signed out, none is shown.
            auth.signOut()
            assertNull(allowance.current)
            watching.cancel()
        }
}

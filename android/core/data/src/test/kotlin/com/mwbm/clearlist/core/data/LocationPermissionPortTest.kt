package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationPermissions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Port of iOS `LocationPermissionTests.grantedLocationAsksForOneFix` (PermissionDeniedTests.swift:229-239, TB9): with
 * location allowed, [LocationService] asks Android for a fix each time one is wanted, and answers when it arrives. The
 * refusals and the prompt, which are the screens' on Android, are StoreLocationsPermissionPortTest's (feature:settings).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocationPermissionPortTest {
    /** Location access a test sets; every fresh fix asked for is counted, and each waits for [arrive]. */
    private class HeldFixes(
        private val access: LocationAccess,
    ) : LocationProvider {
        var fixesAsked = 0
        private val fix = CompletableDeferred<GeoPoint?>()

        fun arrive(at: GeoPoint) {
            fix.complete(at)
        }

        override fun access(): LocationAccess = access

        override suspend fun lastFix(): GeoPoint? = null

        override suspend fun currentFix(): GeoPoint? {
            fixesAsked++
            return fix.await()
        }
    }

    @Test
    fun `granted location asks for one fix`() =
        runTest {
            val provider = HeldFixes(LocationAccess.WHEN_IN_USE)
            val service =
                LocationService(
                    InMemoryStoreLocationStore(),
                    provider,
                    FakeGeofencing(),
                    RecordingStoreArrivalNotices(),
                    listCopies = { emptyList() },
                    accountScope = { "me" },
                    clock = { Instant.parse("2026-10-30T12:00:00Z") },
                )

            val answer = async { service.requestCurrentLocation() }
            launch { service.refreshCurrentLocation() }
            runCurrent()

            assertEquals(2, provider.fixesAsked)
            assertFalse(answer.isCompleted, "answered when the fix arrives")
            val access = service.access()
            assertTrue(LocationPermissions.isAuthorized(access))
            assertNotEquals(LocationAccess.DENIED, access)
            assertFalse(LocationPermissions.canSendArrivalAlerts(access))

            provider.arrive(GeoPoint(51.5014, -0.1419))
            assertEquals(GeoPoint(51.5014, -0.1419), answer.await())
            assertEquals(GeoPoint(51.5014, -0.1419), service.currentLocation())
        }
}

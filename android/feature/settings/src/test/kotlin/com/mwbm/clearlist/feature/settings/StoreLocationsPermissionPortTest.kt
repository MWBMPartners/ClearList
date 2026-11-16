package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeGeofencing
import com.mwbm.clearlist.core.data.GeoPoint
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.LocationPrompt
import com.mwbm.clearlist.core.data.LocationProvider
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.RecordingStoreArrivalNotices
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomStoreLocationStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationPermissions
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.core.featureslogic.LocationRequest
import com.mwbm.clearlist.core.featureslogic.StoreAccessBanner
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Ports of iOS `LocationPermissionTests` (PermissionDeniedTests.swift:180-253, TB9) where Android asks: Settings ▸ Store
 * Locations' view model, which shows Android's location prompts and reads the stored "asked for all the time" flag (iOS's
 * `LocationService` asks itself), over the real [LocationService]. Android has no "restricted" status: a refusal the app
 * can't ask about again is [LocationAccess.DENIED]. The provider counts every fix asked of it, with access or without.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class StoreLocationsPermissionPortTest {
    /** Location access as a test sets it; a position would be there, and every fix asked for is counted. */
    private class CountingProvider : LocationProvider {
        var access = LocationAccess.NOT_DETERMINED
        var fixesAsked = 0

        override fun access(): LocationAccess = access

        override suspend fun lastFix(): GeoPoint? = null

        override suspend fun currentFix(): GeoPoint {
            fixesAsked++
            return GeoPoint(51.5014, -0.1419)
        }
    }

    private val scheduler = TestCoroutineScheduler()
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val db: ClearlistDatabase by lazy {
        inMemoryClearlistDatabase(ApplicationProvider.getApplicationContext<Context>(), StandardTestDispatcher(scheduler))
    }
    private val stores by lazy { RoomStoreLocationStore(db) }
    private val provider = CountingProvider()
    private val settings = InMemoryAppSettings()
    private val viewModels = ViewModelStore()
    private lateinit var location: LocationService

    @Before
    fun mainOnTheTestClock() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
    }

    @After
    fun tearDown() {
        viewModels.clear()
        db.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.page(): StoreLocationsViewModel {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(),
                backgroundScope,
            )
        val lists = RoomListStore(db)
        location =
            LocationService(
                stores,
                provider,
                FakeGeofencing(),
                RecordingStoreArrivalNotices(),
                lists::copies,
                { auth.accountScope },
                { now },
            )
        val prompt = LocationPrompt(InMemoryPreferenceStore())
        val factory =
            viewModelFactory {
                initializer { StoreLocationsViewModel(location, lists, auth, settings, prompt, Clock.fixed(now, ZoneOffset.UTC)) }
            }
        return ViewModelProvider
            .create(viewModels, factory)[UUID.randomUUID().toString(), StoreLocationsViewModel::class]
            .also { runCurrent() }
    }

    private fun StoreLocationsViewModel.read(access: LocationAccess) {
        provider.access = access
        accessChanged(access)
    }

    @Test
    fun `denied or restricted location answers at once with no fix and never asks`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.DENIED)
            val access = vm.state.value.access
            assertFalse(LocationPermissions.isAuthorized(access))
            assertTrue(LocationPermissions.arrivalAlertsNeedSettings(access, requestedAlways = false))
            assertEquals(StoreAccessBanner.LOCATION_REQUIRED, LocationPermissions.banner(access))

            // Add Store's Use Current Location: answered at once, the caller never hangs; nothing asked of Android.
            vm.useCurrentLocation("Tesco Extra")
            assertEquals(LocationProblem.DENIED, vm.state.value.problem)
            assertNull(vm.state.value.ask)
            vm.problemDismissed()
            // Enable Location: only Settings can help now.
            vm.enableArrivalAlerts()
            assertEquals(LocationProblem.DENIED, vm.state.value.problem)
            assertNull(vm.state.value.ask)
            assertFalse(vm.state.value.backgroundDisclosure)

            assertNull(location.requestCurrentLocation())
            location.refreshCurrentLocation()
            runCurrent()
            assertEquals(0, provider.fixesAsked)
            assertTrue(stores.all().isEmpty())
        }

    @Test
    fun `a fix requested before answer waits for the prompt, not for a fix`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.NOT_DETERMINED)

            vm.useCurrentLocation("Tesco Extra")
            runCurrent()

            assertEquals(LocationAsk(LocationRequest.ASK_WHEN_IN_USE, notifications = false), vm.state.value.ask)
            assertEquals(0, provider.fixesAsked)
            assertNull(vm.state.value.problem)
            assertTrue(stores.all().isEmpty())
            val access = vm.state.value.access
            assertFalse(access == LocationAccess.DENIED || LocationPermissions.isAuthorized(access))
        }

    @Test
    fun `arrival alerts need settings only once always was asked for`() =
        runTest(scheduler) {
            settings.set(AppSetting.LOCATION_REQUESTED_ALWAYS, false)
            val vm = page()
            vm.read(LocationAccess.WHEN_IN_USE)
            // Never offered "Allow all the time": Turn On Arrival Alerts asks for it.
            vm.enableArrivalAlerts()
            assertNull(vm.state.value.problem)
            assertEquals(
                LocationRequest.ASK_ALWAYS,
                vm.state.value.ask
                    ?.location,
            )
            vm.askShown()

            // Offered once already: only Android's settings can grant it now.
            settings.set(AppSetting.LOCATION_REQUESTED_ALWAYS, true)
            vm.enableArrivalAlerts()
            assertEquals(LocationProblem.NEEDS_ALWAYS, vm.state.value.problem)
            assertNull(vm.state.value.ask)
            vm.problemDismissed()

            // Allowed all the time: nothing needs Settings, and arrival alerts can go.
            vm.read(LocationAccess.ALWAYS)
            runCurrent()
            val always = vm.state.value.access
            assertNull(LocationPermissions.problem(always, settings[AppSetting.LOCATION_REQUESTED_ALWAYS]))
            assertFalse(LocationPermissions.arrivalAlertsNeedSettings(always, settings[AppSetting.LOCATION_REQUESTED_ALWAYS]))
            assertEquals(StoreAccessBanner.NONE, LocationPermissions.banner(always))
            assertTrue(LocationPermissions.canSendArrivalAlerts(always))
        }
}

package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeGeofencing
import com.mwbm.clearlist.core.data.FakeLocationProvider
import com.mwbm.clearlist.core.data.GeoPoint
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.LocationPrompt
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.RecordingStoreArrivalNotices
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomStoreLocationStore
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.core.featureslogic.LocationRequest
import com.mwbm.clearlist.core.featureslogic.StoreLink
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.StoreLocation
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
 * Settings ▸ Store Locations' view model (iOS `StoreLocationsView` with `LocationService`) over the app's database (in
 * memory), the real [LocationService], and fakes of Android's location access, positions and geofences: the rows and
 * their lists, iOS's order of prompts, Add Store, links and deletes, and what each refusal shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class StoreLocationsViewModelTest {
    private val scheduler = TestCoroutineScheduler()
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val db: ClearlistDatabase by lazy {
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .setQueryCoroutineContext(StandardTestDispatcher(scheduler))
            .build()
    }
    private val stores by lazy { RoomStoreLocationStore(db) }
    private val lists by lazy { RoomListStore(db) }
    private val provider = FakeLocationProvider()
    private val geofencing = FakeGeofencing(provider)
    private val settings = InMemoryAppSettings()
    private val prompt = LocationPrompt(InMemoryPreferenceStore())
    private val viewModels = ViewModelStore()
    private val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY, updatedAt = now)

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
        val location =
            LocationService(stores, provider, geofencing, RecordingStoreArrivalNotices(), lists::copies, { auth.accountScope }, { now })
        val factory =
            viewModelFactory {
                initializer { StoreLocationsViewModel(location, lists, auth, settings, prompt, Clock.fixed(now, ZoneOffset.UTC)) }
            }
        return ViewModelProvider
            .create(
                viewModels,
                factory,
            )[UUID.randomUUID().toString(), StoreLocationsViewModel::class]
            .also { runCurrent() }
    }

    private fun StoreLocationsViewModel.read(access: LocationAccess) {
        provider.access = access
        accessChanged(access)
    }

    @Test
    fun `the rows follow the stores, linking to the account's grocery lists`() =
        runTest(scheduler) {
            lists.insertList(groceries, emptyList())
            lists.insertList(ClearList(name = "Chores", listType = ListType.TODO), emptyList())
            stores.add(
                StoreLocation(name = "Tesco Extra", latitude = 51.5, longitude = -0.12, linkedListId = groceries.id, lastVisitedAt = now),
            )
            val vm = page()
            assertTrue(vm.state.value.loaded)
            val row =
                vm.state.value.rows
                    .single()
            assertEquals("Tesco Extra", row.store.name)
            assertEquals(listOf(StoreLink.None, StoreLink.Linked(groceries.id, "Groceries")), row.links)
            assertEquals(now, vm.state.value.now)

            vm.link(row.store.id, null)
            runCurrent()
            assertEquals(
                StoreLink.None,
                vm.state.value.rows
                    .single()
                    .selected,
            )
            vm.delete(row.store.id)
            runCurrent()
            assertTrue(
                vm.state.value.rows
                    .isEmpty(),
            )
        }

    @Test
    fun `enable location asks for foreground access with notifications, then background once it's granted`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.NOT_DETERMINED)
            vm.enableArrivalAlerts()
            assertEquals(LocationAsk(LocationRequest.ASK_WHEN_IN_USE, notifications = true), vm.state.value.ask)
            vm.askShown()
            assertNull(vm.state.value.ask)
            assertFalse(vm.askedBefore)
            vm.locationAsked()
            assertTrue(vm.askedBefore)

            // iOS asks for Always as a second prompt as soon as When In Use is granted from undetermined.
            provider.access = LocationAccess.WHEN_IN_USE
            vm.promptAnswered(LocationAccess.WHEN_IN_USE)
            runCurrent()
            assertEquals(LocationAsk(LocationRequest.ASK_ALWAYS, notifications = false), vm.state.value.ask)
            vm.askShown()
            // Android only: the disclosure goes up before Android's request, which counts as asked once continued.
            vm.discloseBackgroundLocation()
            assertTrue(vm.state.value.backgroundDisclosure)
            assertFalse(settings[AppSetting.LOCATION_REQUESTED_ALWAYS])
            vm.backgroundDisclosureContinued()
            runCurrent()
            assertFalse(vm.state.value.backgroundDisclosure)
            assertTrue(settings[AppSetting.LOCATION_REQUESTED_ALWAYS])

            // Allowed all the time: the geofences are set.
            stores.add(StoreLocation(name = "Tesco Extra", latitude = 51.5, longitude = -0.12))
            vm.read(LocationAccess.ALWAYS)
            runCurrent()
            assertEquals(listOf("Tesco Extra"), geofencing.monitored.map { it.name })
        }

    @Test
    fun `turn on arrival alerts asks for background once, then only Android's settings can`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.WHEN_IN_USE)
            assertNull(vm.state.value.ask)
            vm.enableArrivalAlerts()
            runCurrent()
            assertEquals(LocationAsk(LocationRequest.ASK_ALWAYS, notifications = true), vm.state.value.ask)
            vm.askShown()
            vm.discloseBackgroundLocation()
            vm.backgroundDisclosureContinued()
            runCurrent()
            vm.promptAnswered(LocationAccess.WHEN_IN_USE)

            vm.enableArrivalAlerts()
            assertNull(vm.state.value.ask)
            assertEquals(LocationProblem.NEEDS_ALWAYS, vm.state.value.problem)
            vm.problemDismissed()
            assertNull(vm.state.value.problem)
        }

    @Test
    fun `the background disclosure comes before every request, and Not Now asks nothing and leaves it to ask again`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.WHEN_IN_USE)
            assertFalse(vm.state.value.backgroundDisclosure)
            vm.enableArrivalAlerts()
            vm.askShown()
            vm.discloseBackgroundLocation()
            assertTrue(vm.state.value.backgroundDisclosure)
            vm.backgroundDisclosureDeclined()
            runCurrent()
            assertFalse(vm.state.value.backgroundDisclosure)
            // Android was never asked: not counted as asked, so Turn On Arrival Alerts asks again (disclosure first).
            assertFalse(settings[AppSetting.LOCATION_REQUESTED_ALWAYS])
            vm.read(LocationAccess.WHEN_IN_USE)
            vm.enableArrivalAlerts()
            assertNull(vm.state.value.problem)
            assertEquals(LocationAsk(LocationRequest.ASK_ALWAYS, notifications = true), vm.state.value.ask)
            vm.askShown()
            vm.discloseBackgroundLocation()
            assertTrue(vm.state.value.backgroundDisclosure)
        }

    @Test
    fun `refused for good, enable location and the plus send the person to Android's settings`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.DENIED)
            vm.enableArrivalAlerts()
            assertEquals(LocationProblem.DENIED, vm.state.value.problem)
            vm.problemDismissed()
            assertFalse(vm.addTapped())
            assertEquals(LocationProblem.DENIED, vm.state.value.problem)
        }

    @Test
    fun `the page's first reading of access changes nothing`() =
        runTest(scheduler) {
            stores.add(StoreLocation(name = "Tesco Extra", latitude = 51.5, longitude = -0.12))
            val vm = page()
            vm.read(LocationAccess.ALWAYS)
            vm.read(LocationAccess.ALWAYS)
            runCurrent()
            assertTrue(geofencing.registrations.isEmpty())
            assertNull(vm.state.value.ask)
        }

    @Test
    fun `add store saves the current position under the trimmed name, asking for access first when never asked`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.NOT_DETERMINED)
            assertTrue(vm.addTapped())
            vm.useCurrentLocation("   ")
            assertNull(vm.state.value.ask)

            vm.useCurrentLocation("  Tesco Extra ")
            assertEquals(LocationAsk(LocationRequest.ASK_WHEN_IN_USE, notifications = false), vm.state.value.ask)
            vm.askShown()
            provider.current = GeoPoint(51.5014, -0.1419)
            provider.access = LocationAccess.WHEN_IN_USE
            vm.promptAnswered(LocationAccess.WHEN_IN_USE)
            runCurrent()

            val saved = stores.all().single()
            assertEquals("Tesco Extra", saved.name)
            assertEquals(51.5014, saved.latitude, 0.0)
            assertNull(saved.linkedListId)
            assertNull(vm.state.value.problem)
            // And, as on iOS, background access is asked for next.
            assertEquals(
                LocationRequest.ASK_ALWAYS,
                vm.state.value.ask
                    ?.location,
            )
        }

    @Test
    fun `refusing the prompt, or no position, says why`() =
        runTest(scheduler) {
            val vm = page()
            vm.read(LocationAccess.NOT_DETERMINED)
            vm.useCurrentLocation("Tesco Extra")
            vm.askShown()
            // Refused, though Android would ask again: iOS's refusal.
            vm.promptAnswered(LocationAccess.NOT_DETERMINED)
            assertEquals(LocationProblem.DENIED, vm.state.value.problem)
            vm.problemDismissed()

            vm.read(LocationAccess.WHEN_IN_USE)
            provider.current = null
            vm.useCurrentLocation("Tesco Extra")
            runCurrent()
            assertEquals(LocationProblem.NO_FIX, vm.state.value.problem)
            assertTrue(stores.all().isEmpty())
        }
}

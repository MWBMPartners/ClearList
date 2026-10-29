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
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomHouseholdStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.HouseholdMemberForm
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Settings ▸ Household's view model (iOS `HouseholdView` and `AddHouseholdMemberSheet`, ViewsHouseholdView.swift) over
 * the app's database (in memory): the single "You" made as it opens, the members oldest first, Add and Delete, and the
 * members reaching a list's people (Someone Else), Analytics' Household Spending and the receipt review's By picker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class HouseholdViewModelTest {
    private val scheduler = TestCoroutineScheduler()
    private val now = Instant.parse("2026-10-29T12:00:00Z")

    private val db: ClearlistDatabase by lazy {
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .setQueryCoroutineContext(StandardTestDispatcher(scheduler))
            .build()
    }
    private val store by lazy { RoomHouseholdStore(db) { now } }
    private val viewModels = ViewModelStore()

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

    /** When the page adds someone: a minute after the store dates a "You" it adds. */
    private val later = now.plusSeconds(60)

    private fun create(): HouseholdViewModel {
        val factory = viewModelFactory { initializer { HouseholdViewModel(store, Clock.fixed(later, ZoneOffset.UTC)) } }
        return ViewModelProvider.create(viewModels, factory)[UUID.randomUUID().toString(), HouseholdViewModel::class]
    }

    private fun TestScope.page(): HouseholdViewModel = create().also { runCurrent() }

    private suspend fun stored(): List<HouseholdMember> = db.householdMemberDao().all().map { it.toDomain() }

    private val you = HouseholdMember(name = "You", isCurrentUser = true, createdAt = Instant.parse("2026-03-01T12:00:00Z"))
    private val sam = HouseholdMember(name = "Sam", emoji = "👦", colorHex = "#FF6B6B", createdAt = Instant.parse("2026-06-14T12:00:00Z"))
    private val jo = HouseholdMember(name = "Jo", emoji = "👩", colorHex = "#5856D6", createdAt = Instant.parse("2026-09-02T12:00:00Z"))

    @Test
    fun `opening a household with nobody in it adds You, and only once`() =
        runTest(scheduler) {
            val vm = create()
            assertFalse("nothing shows before the repair and the read", vm.state.value.loaded)
            runCurrent()
            assertTrue(vm.state.value.loaded)
            val members = vm.state.value.members
            assertEquals(listOf("You"), members.map { it.name })
            assertTrue(members.single().isCurrentUser)
            assertEquals(now, members.single().createdAt)

            page()
            assertEquals(1, stored().size)
        }

    @Test
    fun `the members come oldest first, the user's own row kept`() =
        runTest(scheduler) {
            for (member in listOf(jo, you, sam)) store.add(member)
            val vm = page()
            assertEquals(listOf(you, sam, jo), vm.state.value.members)
        }

    @Test
    fun `a second You (another phone's) is merged into the oldest as the page opens, its receipts with it`() =
        runTest(scheduler) {
            val otherYou = HouseholdMember(name = "You", isCurrentUser = true, createdAt = Instant.parse("2026-04-01T12:00:00Z"))
            for (member in listOf(you, otherYou, sam)) store.add(member)
            val receipt = Receipt(storeName = "Tesco", receiptDate = now, total = 12.0, householdMemberId = otherYou.id)
            db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())
            val vm = page()
            assertEquals(listOf(you, sam), vm.state.value.members)
            assertEquals(
                you.id,
                db
                    .receiptDao()
                    .receipt(receipt.id)
                    ?.toDomain()
                    ?.householdMemberId,
            )
        }

    @Test
    fun `Add adds someone other than the user, as chosen, and nobody without a name`() =
        runTest(scheduler) {
            val vm = page()
            assertFalse(vm.add(HouseholdMemberForm()))
            assertTrue(vm.add(HouseholdMemberForm(name = "Grandma", emoji = "👵", colorHex = "#AF52DE")))
            runCurrent()
            val grandma =
                vm.state.value.members
                    .last()
            assertEquals(
                HouseholdMember(
                    id = grandma.id,
                    name = "Grandma",
                    emoji = "👵",
                    colorHex = "#AF52DE",
                    isCurrentUser = false,
                    createdAt = later,
                ),
                grandma,
            )
            assertEquals(listOf("You", "Grandma"), stored().map { it.name })
        }

    @Test
    fun `Delete removes a member, never the user, and nothing for someone already gone`() =
        runTest(scheduler) {
            for (member in listOf(you, sam, jo)) store.add(member)
            val vm = page()
            vm.delete(sam.id)
            vm.delete(you.id)
            runCurrent()
            assertEquals(listOf(you, jo), vm.state.value.members)
            vm.delete(sam.id)
            runCurrent()
            assertEquals(listOf(you, jo), stored())
        }

    @Test
    fun `Add and Delete finish even when Settings closes as they're made`() =
        runTest(scheduler) {
            for (member in listOf(you, sam)) store.add(member)
            val vm = page()
            vm.add(HouseholdMemberForm(name = "Jo"))
            vm.delete(sam.id)
            viewModels.clear()
            runCurrent()
            assertEquals(listOf("You", "Jo"), stored().map { it.name })
        }

    @Test
    fun `members added here reach a list's people, Analytics and the receipt review`() =
        runTest(scheduler) {
            val vm = page()
            vm.add(HouseholdMemberForm(name = "Sam", emoji = "👦"))
            runCurrent()
            assertEquals(listOf("You", "Sam"), RoomListStore(db).householdMembers().first().map { it.name })
            assertEquals("You", RoomListStore(db).householdMeName().first())
            assertEquals(listOf("You", "Sam"), RoomAnalyticsStore(db).householdMembers().first().map { it.name })
        }

    @Test
    fun `someone a list gave an item to (Someone Else) shows on the page`() =
        runTest(scheduler) {
            val vm = page()
            RoomListStore(db).saveHouseholdMember(HouseholdMember(name = "Lily", colorHex = "#2DD4BF", createdAt = now.plusSeconds(1)))
            runCurrent()
            assertEquals(
                listOf("You", "Lily"),
                vm.state.value.members
                    .map { it.name },
            )
        }
}

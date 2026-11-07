package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * Settings ▸ Household's store on Room ([RoomHouseholdStore]): ports of iOS HouseholdCurrentUserTests
 * (Cycle1RealtimeTests.swift) and Round2SyncTests' `deletingAMemberRemovedElsewhereIsANoOp`, and the members it writes
 * reaching what reads them elsewhere: a list's people (Someone Else, [RoomListStore.householdMembers]) and Analytics'
 * Household Spending and the receipt review's By picker ([RoomAnalyticsStore.householdMembers]).
 */
@RunWith(AndroidJUnit4::class)
class RoomHouseholdStoreTest : DatabaseTest() {
    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private val store get() = RoomHouseholdStore(db) { now }

    private suspend fun stored(): List<HouseholdMember> = db.householdMemberDao().all().map { it.toDomain() }

    private suspend fun currentUsers(): List<HouseholdMember> = stored().filter { it.isCurrentUser }

    private suspend fun save(receipt: Receipt) = db.receiptDao().save(receipt.toEntity(), receipt.itemEntities())

    private suspend fun receipt(id: UUID): Receipt? = db.receiptDao().receipt(id)?.toDomain()

    /** iOS `insertsYouOnlyWhenNoneExists`. */
    @Test
    fun `inserts You only when none exists`() =
        runTest {
            store.add(HouseholdMember(name = "Sam"))
            store.ensureSingleCurrentUser()
            store.ensureSingleCurrentUser()

            val you = currentUsers()
            assertEquals(1, you.size)
            assertEquals("You", you.first().name)
            assertEquals(now, you.first().createdAt)
            assertEquals(2, stored().size)
        }

    /** iOS `keepsOldestCurrentUserAndMovesDuplicateReceiptsToIt`. */
    @Test
    fun `keeps oldest current user and moves duplicate receipts to it`() =
        runTest {
            val oldest = HouseholdMember(name = "Xav", isCurrentUser = true, createdAt = Instant.ofEpochSecond(100))
            val newer = HouseholdMember(name = "You", isCurrentUser = true, createdAt = Instant.ofEpochSecond(200))
            val newest = HouseholdMember(name = "You", isCurrentUser = true, createdAt = Instant.ofEpochSecond(300))
            val partner = HouseholdMember(name = "Sam", createdAt = Instant.ofEpochSecond(50))
            for (member in listOf(newest, partner, newer, oldest)) store.add(member)
            val fromNewer = Receipt(storeName = "Tesco", receiptDate = T0, total = 12.0, householdMemberId = newer.id)
            val fromPartner = Receipt(storeName = "Aldi", receiptDate = T0, total = 8.0, householdMemberId = partner.id)
            val unassigned = Receipt(storeName = "Lidl", receiptDate = T0, total = 5.0)
            for (receipt in listOf(fromNewer, fromPartner, unassigned)) save(receipt)

            store.ensureSingleCurrentUser()

            assertEquals(setOf(oldest.id, partner.id), stored().map { it.id }.toSet())
            assertEquals(oldest.id, receipt(fromNewer.id)?.householdMemberId)
            assertEquals(partner.id, receipt(fromPartner.id)?.householdMemberId)
            assertNull(receipt(unassigned.id)?.householdMemberId)
        }

    /** iOS `equalCreationDatesKeepTheSameSurvivorRegardlessOfInsertOrder`. */
    @Test
    fun `equal creation dates keep the same survivor regardless of insert order`() =
        runTest {
            val created = Instant.ofEpochSecond(100)
            val lowId = UUID.fromString("00000000-0000-0000-0000-00000000000A")
            val highId = UUID.fromString("00000000-0000-0000-0000-00000000000B")
            for (order in listOf(listOf(lowId, highId), listOf(highId, lowId))) {
                for (member in stored()) db.householdMemberDao().delete(member.id)
                for (id in order) store.add(HouseholdMember(id = id, name = "You", isCurrentUser = true, createdAt = created))
                store.ensureSingleCurrentUser()
                assertEquals(listOf(lowId), currentUsers().map { it.id })
            }
        }

    /** iOS `deletingAMemberRemovedElsewhereIsANoOp` (Round2SyncTests.swift). */
    @Test
    fun `deleting a member removed elsewhere is a no-op`() =
        runTest {
            val you = HouseholdMember(name = "You", isCurrentUser = true, createdAt = T0)
            val alex = HouseholdMember(name = "Alex", createdAt = T0.plusSeconds(1))
            val sam = HouseholdMember(name = "Sam", createdAt = T0.plusSeconds(2))
            for (member in listOf(you, alex, sam)) store.add(member)

            // Removed elsewhere while the question was up.
            db.householdMemberDao().delete(alex.id)
            store.delete(alex.id)
            store.delete(sam.id)
            store.delete(you.id)

            assertEquals(listOf("You"), stored().map { it.name })
        }

    @Test
    fun `members come oldest first and follow each change`() =
        runTest {
            val you = HouseholdMember(name = "You", isCurrentUser = true, createdAt = T0)
            val sam = HouseholdMember(name = "Sam", emoji = "👦", colorHex = "#FF6B6B", createdAt = T0.plusSeconds(60))
            store.members().test {
                assertEquals(emptyList<HouseholdMember>(), awaitItem())
                store.add(sam)
                assertEquals(listOf(sam), awaitItem())
                store.add(you)
                assertEquals(listOf(you, sam), awaitItem())
                store.delete(sam.id)
                assertEquals(listOf(you), awaitItem())
            }
        }

    @Test
    fun `members added here are who a list's items can go to, and whom Analytics and the review credit receipts to`() =
        runTest {
            val you = HouseholdMember(name = "You", isCurrentUser = true, createdAt = T0)
            val grandma = HouseholdMember(name = "Grandma", emoji = "👵", colorHex = "#AF52DE", createdAt = T0.plusSeconds(60))
            store.add(grandma)
            store.add(you)
            assertEquals(listOf(you, grandma), RoomListStore(db).householdMembers().first())
            assertEquals("You", RoomListStore(db).householdMeName().first())
            assertEquals(listOf(you, grandma), RoomAnalyticsStore(db).householdMembers().first())
        }

    @Test
    fun `someone the list screen added (Someone Else) shows in Household`() =
        runTest {
            val sam = HouseholdMember(name = "Sam", colorHex = "#2DD4BF", createdAt = T0)
            RoomListStore(db).saveHouseholdMember(sam)
            assertEquals(listOf(sam), store.members().first())
        }
}

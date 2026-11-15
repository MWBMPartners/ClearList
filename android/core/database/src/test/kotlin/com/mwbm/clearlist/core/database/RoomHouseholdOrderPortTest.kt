package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/** Port of iOS `ViewOrderTests.theOneCurrentUserIsTheOldestOnTies` (ViewsRuntimeTests.swift, IOS-E03), over Room. */
@RunWith(AndroidJUnit4::class)
class RoomHouseholdOrderPortTest : DatabaseTest() {
    private val when0 = Instant.ofEpochSecond(1_700_000_000)
    private val store get() = RoomHouseholdStore(db) { when0 }

    /** Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash, then some at random. */
    private val crafted: List<UUID> =
        listOf(
            "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000009",
            "00000000-0000-4000-8000-00000000000b",
            "A0000000-0000-4000-8000-000000000000",
            "90000000-0000-4000-8000-000000000000",
            "b0000000-0000-4000-8000-000000000000",
            "0000000a-0000-4000-8000-000000000000",
            "00000009-0000-4000-8000-000000000000",
            "00000000-a000-4000-8000-000000000000",
            "00000000-9000-4000-8000-000000000000",
            "00000000-0000-4000-F000-000000000000",
            "00000000-0000-4000-8000-F00000000000",
            "00000000-0000-4000-8000-100000000000",
            "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
            "ffffffff-ffff-4fff-bfff-fffffffffffe",
            "00000000-0000-0000-0000-000000000000",
        ).map(UUID::fromString) + List(24) { UUID.randomUUID() }

    private suspend fun stored(): List<HouseholdMember> = db.householdMemberDao().all().map { it.toDomain() }

    private suspend fun clear() {
        for (member in stored()) db.householdMemberDao().delete(member.id)
    }

    /** The household's one "You" is the oldest, the id breaking a tie; the others go. */
    @Test
    fun theOneCurrentUserIsTheOldestOnTies() =
        runTest {
            for (ids in listOf(crafted.take(16), crafted.takeLast(12), listOf(crafted[0], crafted[1], crafted[2]))) {
                clear()
                for (id in ids) store.add(HouseholdMember(id = id, name = "You", isCurrentUser = true, createdAt = when0))
                store.add(HouseholdMember(name = "Sam", isCurrentUser = false, createdAt = when0.minusSeconds(600)))
                store.ensureSingleCurrentUser()
                val kept = stored().filter { it.isCurrentUser }
                assertEquals(listOf(ids.minBy { it.toString().uppercase() }), kept.map { it.id })
                assertEquals("Only the others stay", 2, stored().size)
            }
            // An older one beats any id.
            clear()
            for (id in crafted.take(5)) store.add(HouseholdMember(id = id, name = "You", isCurrentUser = true, createdAt = when0))
            val oldest = Instant.ofEpochSecond(1_600_000_000)
            store.add(HouseholdMember(id = crafted[3], name = "Oldest", isCurrentUser = true, createdAt = oldest))
            store.ensureSingleCurrentUser()
            assertEquals(listOf("Oldest"), stored().map { it.name })
        }
}

package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings ▸ Back Up Unassigned Personal Lists on Room (iOS `AccountDataMigration.adoptUnassignedPersonalLists`,
 * ServicesAccountLifecycle.swift:104-111): every personal list no account backs up (unassigned, or none) becomes the
 * signed-in account's, templates and archived lists too; another account's lists and shared copies stay as they are.
 */
@RunWith(AndroidJUnit4::class)
class AdoptUnassignedPersonalListsTest : DatabaseTest() {
    private val store by lazy { RoomListStore(db) }

    private fun list(
        n: Int,
        backup: String?,
        name: String,
    ) = ClearList(id = id(n), name = name, backupAccountScope = backup, createdAt = T0, updatedAt = T0)

    @Test
    fun `unassigned personal lists become the account's, and nothing else changes`() =
        runTest {
            store.insertList(list(1, ClearList.UNASSIGNED_SCOPE, "Before sign-in"))
            store.insertList(list(2, null, "From an old build"))
            store.insertList(list(3, ClearList.UNASSIGNED_SCOPE, "Weekly").copy(isTemplate = true))
            store.insertList(list(4, ClearList.UNASSIGNED_SCOPE, "Last trip").copy(isArchived = true))
            store.insertList(list(5, ACCOUNT_B, "B's"))
            store.insertList(list(6, ACCOUNT_A, "Already A's"))
            store.insertList(
                ClearList(
                    id = id(7),
                    name = "Party",
                    isSharedRemotely = true,
                    sharedAccountScope = ACCOUNT_B,
                    shareRole = ShareRole.EDITOR,
                    backupAccountScope = ClearList.UNASSIGNED_SCOPE,
                    createdAt = T0,
                    updatedAt = T0,
                ),
            )

            assertEquals(4, store.adoptUnassignedPersonalLists(ACCOUNT_A))

            val backups = db.clearListDao().allLists().associate { it.name to it.backupAccountScope }
            assertEquals(ACCOUNT_A, backups["Before sign-in"])
            assertEquals(ACCOUNT_A, backups["From an old build"])
            assertEquals(ACCOUNT_A, backups["Weekly"])
            assertEquals(ACCOUNT_A, backups["Last trip"])
            assertEquals(ACCOUNT_B, backups["B's"])
            assertEquals(ACCOUNT_A, backups["Already A's"])
            assertEquals(ClearList.UNASSIGNED_SCOPE, backups["Party"])
            // Done once, again changes nothing.
            assertEquals(0, store.adoptUnassignedPersonalLists(ACCOUNT_A))
        }
}

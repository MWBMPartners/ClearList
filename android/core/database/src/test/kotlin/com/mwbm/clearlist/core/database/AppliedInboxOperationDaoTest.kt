package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.AppliedInboxOperationEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppliedInboxOperationDaoTest : DatabaseTest() {
    private val markers get() = db.appliedInboxOperationDao()

    @Test
    fun `markers are per account and recording one twice is harmless`() =
        runTest {
            markers.insert(AppliedInboxOperationEntity(id(1), ACCOUNT_A))
            markers.insert(AppliedInboxOperationEntity(id(1), ACCOUNT_A))
            markers.insert(AppliedInboxOperationEntity(id(2), ACCOUNT_B))

            assertEquals(listOf(id(1)), markers.applied(ACCOUNT_A, listOf(id(1), id(2), id(3))))
            assertEquals(listOf(id(2)), markers.applied(ACCOUNT_B, listOf(id(1), id(2))))
        }

    @Test
    fun `acknowledged markers and a removed account's markers go`() =
        runTest {
            markers.insert(AppliedInboxOperationEntity(id(1), ACCOUNT_A))
            markers.insert(AppliedInboxOperationEntity(id(2), ACCOUNT_A))
            markers.insert(AppliedInboxOperationEntity(id(1), ACCOUNT_B))

            assertEquals(1, markers.delete(ACCOUNT_A, listOf(id(1))))
            assertEquals(listOf(id(2)), markers.applied(ACCOUNT_A, listOf(id(1), id(2))))
            assertEquals(listOf(id(1)), markers.applied(ACCOUNT_B, listOf(id(1))))

            assertEquals(1, markers.deleteScope(ACCOUNT_B))
            assertEquals(emptyList<Any>(), markers.applied(ACCOUNT_B, listOf(id(1))))
        }
}

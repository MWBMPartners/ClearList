package com.mwbm.clearlist.feature.bills

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillSyncError
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomBillStore
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/** A fresh in-memory database and the personal bill store over it (what a personal list's bills use). */
internal class BillRoom(
    /** Where Room's queries run: a test's own scheduler, so the flows it reads move with virtual time. */
    queries: CoroutineContext = Dispatchers.IO,
) {
    val db: ClearlistDatabase =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .setQueryCoroutineContext(queries)
            .build()
    val store = RoomBillStore(db) { Instant.parse("2026-11-07T19:00:00Z") }

    fun close() = db.close()

    /** Dishoom: Pasta £12.00, 2 × Wine £30.00 (£15.00 each); You and Sam (a guest); You paid (iOS BillEditorFormTests.makeBill). */
    suspend fun makeBill(): BillSnapshot =
        store.create(
            BillDraft(
                currency = "GBP",
                merchant = "Dishoom",
                billDate = "2026-11-07",
                lines =
                    listOf(
                        BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200),
                        BillDraft.Line(name = "Wine", quantity = 2, unitPriceMinor = 1500, totalMinor = 3000),
                    ),
            ),
            null,
            listOf(BillPerson.Me, BillPerson.Guest("Sam")),
            BillPerson.Me,
            BillMode.ONE_PAID,
        )
}

internal val GB: Locale = Locale.UK
internal const val UNIT: Long = BillMath.PARTS_PER_UNIT

/** A store that fails one chosen call once, to test carrying on after a failed save (iOS `FlakyBillStore`). */
internal class FlakyBillStore(
    private val inner: BillStore,
) : BillStore by inner {
    val failOnce: MutableSet<String> = mutableSetOf()

    class Failure : Exception("flaky")

    private fun check(name: String) {
        if (failOnce.remove(name)) throw Failure()
    }

    override suspend fun update(bill: BillSnapshot) {
        check("update")
        inner.update(bill)
    }

    override suspend fun addParticipant(
        person: BillPerson,
        bill: UUID,
    ): UUID {
        check("addParticipant")
        return inner.addParticipant(person, bill)
    }

    override suspend fun removeParticipant(
        participant: UUID,
        bill: UUID,
    ) {
        check("removeParticipant")
        inner.removeParticipant(participant, bill)
    }

    override suspend fun addLine(
        line: BillDraft.Line,
        bill: UUID,
    ): UUID {
        check("addLine")
        return inner.addLine(line, bill)
    }

    override suspend fun updateLine(
        line: BillSnapshot.Line,
        bill: UUID,
    ) {
        check("updateLine")
        inner.updateLine(line, bill)
    }

    override suspend fun removeLine(
        line: UUID,
        bill: UUID,
    ) {
        check("removeLine")
        inner.removeLine(line, bill)
    }
}

/** The environment the view models read, over one store, with scripted members and refusals. */
internal class FakeBillEnvironment(
    private val store: BillStore,
    var members: List<ListShareMember> = emptyList(),
    override val myUserId: String? = null,
    var canCreate: Boolean = true,
    override val currency: String = "GBP",
    var household: List<String> = emptyList(),
) : BillEnvironment {
    val refused = MutableStateFlow<BillSyncError?>(null)
    val cleared = mutableListOf<BillSyncError>()
    val opened = mutableListOf<UUID>()

    override fun store(shared: Boolean): BillStore = store

    override val refusals: StateFlow<BillSyncError?> get() = refused

    override fun clearRefusal(shown: BillSyncError) {
        cleared += shown
        if (refused.value == shown) refused.value = null
    }

    /** The server's "I didn't have any" probe answer (null: not asked yet). */
    val extras = MutableStateFlow<Boolean?>(null)

    override val extrasAvailable: StateFlow<Boolean?> get() = extras

    override fun open(listId: UUID) {
        opened += listId
    }

    override fun members(listId: UUID?): Flow<List<ListShareMember>> = flowOf(members)

    override suspend fun canCreate(scope: BillScope): Boolean = canCreate

    /** How many times the household's names were asked for (the guest suggestions' reads). */
    var householdReads = 0

    override fun householdNames(): Flow<List<String>> {
        householdReads++
        return flowOf(household)
    }

    override fun allPersonalBills(): Flow<List<BillSnapshot>> = flowOf(emptyList())
}

/** A store whose [addParticipant] waits for [gate]: a save that is still running while the test types. */
internal class GatedStore(
    private val inner: BillStore,
) : BillStore by inner {
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()

    override suspend fun addParticipant(
        person: BillPerson,
        bill: UUID,
    ): UUID {
        gate.await()
        return inner.addParticipant(person, bill)
    }
}

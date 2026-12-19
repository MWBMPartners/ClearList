package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.WidgetApprovals
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.network.ReviewReply
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * iOS `CompanionReviewTests` (ios/ClearlistTests/CompanionReviewTests.swift, docs/widgets/DESIGN.md W18, W19), against a fake
 * [ReviewBackend]: success, the offline queue and its drain, 401, 42501 and other errors, the notices, and the optimistic
 * approval and its revert.
 */
class CompanionReviewsTest {
    private val scope = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val listId = "0a1b2c3d-0000-4000-8000-000000000009"
    private val first = "11111111-0000-4000-8000-000000000001"
    private val second = "11111111-0000-4000-8000-000000000002"
    private val now = Instant.parse("2026-12-19T10:00:00Z")

    private class Backend : ReviewBackend {
        var session = true
        var failure: Throwable? = null
        var hang = false
        val calls = mutableListOf<Triple<UUID, List<UUID>, ReviewAction>>()

        override val hasSession: Boolean get() = session

        override suspend fun review(
            listId: UUID,
            items: List<UUID>,
            action: ReviewAction,
        ): ReviewReply {
            calls += Triple(listId, items, action)
            if (hang) delay(60_000)
            failure?.let { throw it }
            return ReviewReply(listId, items, emptyList(), emptyList(), emptyList())
        }
    }

    private class Notices : ReviewNotices {
        val written = mutableListOf<String>()
        var cleared = 0

        override suspend fun write(
            accountScope: String,
            text: String,
            now: Instant,
        ) {
            written += text
        }

        override suspend fun clear(accountScope: String) {
            cleared++
        }
    }

    private val texts =
        object : ReviewTexts {
            override fun notAdmin(list: String?) = "You can't approve ticks on ${list ?: "this list"} any more."

            override val signIn = "Sign in to ClearList to approve."
            override val failed = "Couldn't approve. Open ClearList to try again."
        }

    private fun list(admin: Boolean? = true) =
        WidgetListSnapshot.SAMPLE.copy(
            id = listId,
            name = "Home chores",
            accountScope = scope,
            isAdmin = admin,
            isShared = true,
            items =
                listOf(first, second).map {
                    WidgetItemSnapshot(it, "Water plants", "🪴", 1.0, "each", false, isPending = true, tick = "pending", pendingBy = "Mia")
                },
        )

    private class Rig(
        val backend: Backend,
        val notices: Notices,
        val prefs: InMemoryPreferenceStore,
        val reviews: CompanionReviews,
    )

    private fun rig(
        lists: List<WidgetListSnapshot> = listOf(list()),
        prefs: InMemoryPreferenceStore = InMemoryPreferenceStore(),
        backend: Backend = Backend(),
        timeoutMillis: Long = 10_000,
    ): Rig {
        val notices = Notices()
        return Rig(
            backend,
            notices,
            prefs,
            CompanionReviews(prefs, backend, notices, texts, { lists }, { scope }, { now }, timeoutMillis.milliseconds),
        )
    }

    @Test
    fun `an approval is sent with the app's session and clears the notices`() =
        runTest {
            val rig = rig()
            val outcome = rig.reviews.perform(listId, listOf(first), scope)
            assertEquals(CompanionReviews.Outcome.Approved, outcome)
            assertEquals(listOf(ReviewAction.CONFIRM), rig.backend.calls.map { it.third })
            assertEquals(
                listOf(UUID.fromString(first)),
                rig.backend.calls
                    .single()
                    .second,
            )
            assertEquals(1, rig.notices.cleared)
            assertTrue(rig.notices.written.isEmpty())
            // The server answered: the optimistic approval is over and Room holds the truth.
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
        }

    @Test
    fun `a person who doesn't approve on the list gets a notice and nothing is sent`() =
        runTest {
            val rig = rig(lists = listOf(list(admin = false)))
            val outcome = rig.reviews.perform(listId, listOf(first), scope)
            assertEquals(CompanionReviews.Outcome.Refused("You can't approve ticks on Home chores any more."), outcome)
            assertTrue(rig.backend.calls.isEmpty())
            assertEquals(listOf("You can't approve ticks on Home chores any more."), rig.notices.written)
        }

    @Test
    fun `a list that is gone is refused the same way`() =
        runTest {
            val rig = rig(lists = emptyList())
            assertEquals(
                CompanionReviews.Outcome.Refused("You can't approve ticks on this list any more."),
                rig.reviews.perform(listId, listOf(first), scope),
            )
            assertTrue(rig.backend.calls.isEmpty())
        }

    @Test
    fun `a widget drawn for another account does nothing`() =
        runTest {
            val rig = rig()
            assertEquals(CompanionReviews.Outcome.Refused(""), rig.reviews.perform(listId, listOf(first), "someone-else"))
            assertTrue(rig.backend.calls.isEmpty())
            assertTrue(rig.notices.written.isEmpty())
        }

    @Test
    fun `offline the review is queued and still shown approved`() =
        runTest {
            val rig = rig(backend = Backend().apply { failure = IOException("offline") })
            assertEquals(CompanionReviews.Outcome.Queued, rig.reviews.perform(listId, listOf(first, second), scope))
            assertEquals(setOf(first, second), rig.reviews.approved.value)
            assertTrue(rig.reviews.hasQueued())
            assertTrue(rig.notices.written.isEmpty())
        }

    @Test
    fun `a call that takes longer than the limit is queued`() =
        runTest {
            val rig = rig(backend = Backend().apply { hang = true }, timeoutMillis = 50)
            assertEquals(CompanionReviews.Outcome.Queued, rig.reviews.perform(listId, listOf(first), scope))
            assertEquals(setOf(first), rig.reviews.approved.value)
        }

    @Test
    fun `the queue drains in order once the app is online, and a repeat is harmless`() =
        runTest {
            val backend = Backend().apply { failure = IOException("offline") }
            val rig = rig(backend = backend)
            rig.reviews.perform(listId, listOf(first), scope)
            rig.reviews.perform(listId, listOf(second), scope)
            backend.calls.clear()
            // Still offline: nothing leaves the queue.
            rig.reviews.drain(scope)
            assertEquals(1, backend.calls.size)
            assertTrue(rig.reviews.hasQueued())
            backend.failure = null
            backend.calls.clear()
            rig.reviews.drain(scope)
            assertEquals(listOf(UUID.fromString(first), UUID.fromString(second)), backend.calls.flatMap { it.second })
            assertFalse(rig.reviews.hasQueued())
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
            assertEquals(1, rig.notices.cleared)
            rig.reviews.drain(scope)
            assertEquals(2, backend.calls.size)
        }

    @Test
    fun `a refusal while draining drops the entry and writes a notice`() =
        runTest {
            val backend = Backend().apply { failure = IOException("offline") }
            val rig = rig(backend = backend)
            rig.reviews.perform(listId, listOf(first), scope)
            backend.failure = GroupError(GroupError.Reason.NOT_ADMIN, 403, "42501", null)
            rig.reviews.drain(scope)
            assertFalse(rig.reviews.hasQueued())
            assertEquals(listOf("You can't approve ticks on Home chores any more."), rig.notices.written)
        }

    @Test
    fun `no session reverts the approval and asks to sign in`() =
        runTest {
            val rig = rig(backend = Backend().apply { session = false })
            val outcome = rig.reviews.perform(listId, listOf(first), scope)
            assertEquals(CompanionReviews.Outcome.Refused("Sign in to ClearList to approve."), outcome)
            assertTrue(rig.backend.calls.isEmpty())
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
            assertEquals(listOf("Sign in to ClearList to approve."), rig.notices.written)
        }

    @Test
    fun `a 401 reverts and asks to sign in`() =
        runTest {
            val rig = rig(backend = Backend().apply { failure = SupabaseError.Http(401, "JWT expired") })
            assertEquals(
                CompanionReviews.Outcome.Refused("Sign in to ClearList to approve."),
                rig.reviews.perform(listId, listOf(first), scope),
            )
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
            assertFalse(rig.reviews.hasQueued())
        }

    @Test
    fun `42501 reverts and says the person can't approve there any more`() =
        runTest {
            val rig = rig(backend = Backend().apply { failure = GroupError(GroupError.Reason.NOT_ADMIN, 403, "42501", null) })
            val outcome = rig.reviews.perform(listId, listOf(first), scope)
            assertEquals(CompanionReviews.Outcome.Refused("You can't approve ticks on Home chores any more."), outcome)
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
            assertFalse(rig.reviews.hasQueued())
        }

    @Test
    fun `anything else reverts with the general notice`() =
        runTest {
            val rig = rig(backend = Backend().apply { failure = IllegalStateException("boom") })
            assertEquals(
                CompanionReviews.Outcome.Refused("Couldn't approve. Open ClearList to try again."),
                rig.reviews.perform(listId, listOf(first), scope),
            )
            assertTrue(
                rig.reviews.approved.value
                    .isEmpty(),
            )
        }

    @Test
    fun `a queue that was kept is shown approved after a restart`() =
        runTest {
            val prefs = InMemoryPreferenceStore()
            val offline = Backend().apply { failure = IOException("offline") }
            rig(prefs = prefs, backend = offline).reviews.perform(listId, listOf(first), scope)
            val restarted = rig(prefs = prefs)
            assertTrue(
                restarted.reviews.approved.value
                    .isEmpty(),
            )
            restarted.reviews.restore()
            assertEquals(setOf(first), restarted.reviews.approved.value)
        }

    @Test
    fun `the optimistic approval shows an item ticked, no longer waiting and allowed`() {
        val data = WidgetData(listOf(list()), groceryId = "")
        val shown =
            WidgetApprovals
                .show(data, setOf(first.uppercase()))
                .lists
                .single()
                .items
        assertTrue(shown[0].isChecked)
        assertFalse(shown[0].isPending)
        assertEquals("allowed", shown[0].tick)
        assertEquals(null, shown[0].pendingBy)
        // The other item is untouched.
        assertTrue(shown[1].isPending)
        assertEquals(data, WidgetApprovals.show(data, emptySet()))
    }

    @Test
    fun `item ids are lowercase valid unique and capped`() =
        runTest {
            val many = (1..80).map { "11111111-0000-4000-8000-%012d".format(it) }
            val rig = rig(lists = listOf(list().copy(items = emptyList())))
            rig.reviews.perform(listId, listOf(first.uppercase(), first, "nope", "", second), scope)
            assertEquals(
                listOf(UUID.fromString(first), UUID.fromString(second)),
                rig.backend.calls
                    .single()
                    .second,
            )
            rig.backend.calls.clear()
            rig.reviews.perform(listId, many, scope)
            assertEquals(
                CompanionReviews.MAX_ITEMS,
                rig.backend.calls
                    .single()
                    .second.size,
            )
            assertEquals(CompanionReviews.Outcome.Refused(""), rig.reviews.perform(listId, listOf("nope", ""), scope))
        }

    @Test
    fun `failures are sorted the way W18 says they are`() =
        runTest {
            val late = checkNotNull(runCatching { withTimeout(1.milliseconds) { delay(1_000) } }.exceptionOrNull())

            fun classify(error: Throwable) = ReviewFailure.classify(error)
            assertEquals(ReviewFailure.NETWORK, classify(IOException("offline")))
            assertEquals(ReviewFailure.NETWORK, classify(late))
            assertEquals(ReviewFailure.SIGNED_OUT, classify(SupabaseError.NotAuthenticated()))
            assertEquals(ReviewFailure.SIGNED_OUT, classify(SupabaseError.Http(401, "")))
            assertEquals(ReviewFailure.SIGNED_OUT, classify(GroupError(GroupError.Reason.OTHER, 401, null, null)))
            assertEquals(ReviewFailure.REFUSED, classify(GroupError(GroupError.Reason.NOT_ADMIN, 403, "42501", null)))
            assertEquals(ReviewFailure.REFUSED, classify(GroupError(GroupError.Reason.FORBIDDEN, 403, null, null)))
            assertEquals(ReviewFailure.REFUSED, classify(GroupError(GroupError.Reason.OTHER, 403, null, null)))
            assertEquals(ReviewFailure.REFUSED, classify(SupabaseError.Http(400, "")))
            assertEquals(ReviewFailure.NETWORK, classify(GroupError(GroupError.Reason.OTHER, 503, null, null)))
            assertEquals(ReviewFailure.OTHER, classify(IllegalStateException("x")))
        }

    @Test
    fun `a signed-out drain changes nothing`() =
        runTest {
            val backend = Backend().apply { failure = IOException("offline") }
            val rig = rig(backend = backend)
            rig.reviews.perform(listId, listOf(first), scope)
            backend.calls.clear()
            backend.session = false
            rig.reviews.drain(scope)
            assertTrue(backend.calls.isEmpty())
            assertTrue(rig.reviews.hasQueued())
        }

    @Test
    fun `the queue drains confirm and reject in order and acknowledges what was sent`() =
        runTest {
            val backend = Backend().apply { failure = IOException("offline") }
            val rig = rig(backend = backend)
            rig.reviews.perform(listId, listOf(first), scope)
            rig.reviews.perform(listId, listOf(second), scope, ReviewAction.REJECT)
            backend.failure = null
            backend.calls.clear()
            rig.reviews.drain(scope)
            assertEquals(listOf(ReviewAction.CONFIRM, ReviewAction.REJECT), backend.calls.map { it.third })
            assertFalse(rig.reviews.hasQueued())
        }
}

package com.mwbm.clearlist.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of iOS ShareAndCycleTests' `anOutgoingShareDoesNotComeBackAsAJoin`, plus the share-sheet timing. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutgoingShareTest {
    @Test
    fun `an outgoing share does not come back as a join`() {
        val share = OutgoingShare()
        share.suppress("abc123")
        val url = "https://clearl1st.mwbm.io/join?token=abc123"
        assertTrue(share.isSuppressed("abc123"))
        assertNull(share.incomingToken(url))
        share.release("abc123")
        assertEquals("abc123", share.incomingToken(url))
        assertNull(share.incomingToken("https://clearl1st.mwbm.io/lists"))
    }

    @Test
    fun `sharing an invite ignores its echo until two seconds after the sheet closes`() =
        runTest {
            val share = OutgoingShare()
            val prepared = share.prepare(ShareLinks.listInvite("abc123"), "Join my list")
            assertEquals("Join my list\nhttps://clearl1st.mwbm.io/join?token=abc123", prepared.text)
            assertEquals("abc123", prepared.token)
            assertNull(share.incomingToken("clearlist://joinList?token=abc123"))

            launch { share.finished(prepared) }
            advanceTimeBy(OutgoingShare.RELEASE_DELAY.inWholeMilliseconds - 1)
            runCurrent()
            assertTrue(share.isSuppressed("abc123"))
            advanceTimeBy(1)
            runCurrent()
            assertFalse(share.isSuppressed("abc123"))
        }

    @Test
    fun `sharing the app link suppresses nothing`() =
        runTest {
            val share = OutgoingShare()
            val prepared = share.prepare(ShareLinks.APP, "Try ClearList")
            assertNull(prepared.token)
            assertEquals("Try ClearList\n${ShareLinks.APP}", prepared.text)
            share.finished(prepared)
        }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInvite
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sending an invite link from the share sheet (iOS `joinURLString`, `OutgoingShare.present`). */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteSharingTest {
    private val tokens = InMemoryInviteTokenStore()
    private val outgoing = OutgoingShare()
    private val made = ShareInvite("INV-1", "list", "editor", "2026-11-05T09:00:00+00:00")

    @Test
    fun `only an invite made on this device has a link to send`() =
        runTest {
            val sharing = InviteSharing(tokens, outgoing, backgroundScope)
            assertNull(sharing.link(made))
            tokens.save("0123456789abcdef0123456789abcdef", "inv-1")
            assertEquals("https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef", sharing.link(made))
        }

    @Test
    fun `a link being sent never comes back as a join until two seconds after the share sheet closes`() =
        runTest {
            val sharing = InviteSharing(tokens, outgoing, backgroundScope)
            val prepared = sharing.prepare("https://clearl1st.mwbm.io/join?token=abc123", "Tap to join Party on ClearList:")
            assertEquals("Tap to join Party on ClearList:\nhttps://clearl1st.mwbm.io/join?token=abc123", prepared.text)
            assertNull(outgoing.incomingToken("https://clearl1st.mwbm.io/join?token=abc123"))
            sharing.finished(prepared)
            advanceTimeBy(OutgoingShare.RELEASE_DELAY.inWholeMilliseconds - 1)
            runCurrent()
            assertTrue(outgoing.isSuppressed("abc123"))
            advanceTimeBy(1)
            runCurrent()
            assertFalse(outgoing.isSuppressed("abc123"))
        }
}

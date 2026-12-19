package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.JoinCode
import com.mwbm.clearlist.core.network.SupabaseError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Ports of iOS JoinCodeTests ("Code for a Watch", docs/widgets/DESIGN.md §8.6; API_CONTRACT §3.43): how the answer of `clearlist_create_join_code` is read. */
class JoinCodeTest {
    private suspend fun ok(
        code: String,
        expiresAt: String = "2026-12-20T10:15:00Z",
    ) = joinCodeResult { JoinCode(code, expiresAt) }

    private suspend fun refused(
        status: Int,
        message: String,
        code: String? = null,
    ) = joinCodeResult { throw SupabaseError.Http(status, message, code) }

    @Test
    fun `a code comes with its expiry`() =
        runTest {
            assertEquals(WatchCodeResult.Made("ABCDE-FGHJK", Instant.ofEpochSecond(1_797_761_700)), ok("ABCDE-FGHJK"))
        }

    @Test
    fun `malformed codes are failures`() =
        runTest {
            for (code in listOf("ABCDEFGHJK", "ABCDE-FGHJ", "ABCDE-FGHJL", "abcde-fghjk", "ABCDE-FGHJKM", "ABCDE-FGHIK")) {
                assertIs<WatchCodeResult.Failed>(ok(code), code)
            }
            // No expiry, or not a JSON object at all: the reply can't be read.
            assertIs<WatchCodeResult.Failed>(joinCodeResult { throw SerializationException("missing expiresAt") })
            assertIs<WatchCodeResult.Failed>(joinCodeResult { throw SerializationException("not json") })
        }

    @Test
    fun `the switch being off is matched on the error code not the status`() =
        runTest {
            for (status in listOf(400, 403, 404, 500)) {
                assertEquals(WatchCodeResult.Off, refused(status, "join_codes_off", "0A000"), "$status")
            }
            assertEquals(WatchCodeResult.Off, refused(400, "join_codes_off"))
        }

    @Test
    fun `a server without the migration reads as off`() =
        runTest {
            assertEquals(WatchCodeResult.Off, refused(404, "Could not find the function", "PGRST202"))
            // A different 404 is not "off".
            assertIs<WatchCodeResult.Failed>(refused(404, "", "PGRST999"))
        }

    @Test
    fun `the other refusals are told`() =
        runTest {
            assertIs<WatchCodeResult.Forbidden>(refused(403, "forbidden", "42501"))
            assertIs<WatchCodeResult.SignedOut>(refused(403, "NOT_AUTHENTICATED", "42501"))
            assertIs<WatchCodeResult.SignedOut>(refused(401, ""))
            assertEquals(WatchCodeResult.InviteUnusable, refused(400, "invite_unusable", "23514"))
            assertIs<WatchCodeResult.Failed>(refused(500, ""))
        }
}

package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import java.util.UUID

/** API_CONTRACT §15.7 and §15.8 (ClearList V2 G8): a server without the calls is quietly "no"; a refusal is not. */
class InboxReviewedWireTest {
    private val calls = mutableListOf<String>()

    private fun transport(
        status: Int,
        reply: String,
    ) = InboxTransport { name, body ->
        calls += "$name $body"
        HttpResponse(status, reply)
    }

    private val missing = """{"code":"PGRST202"}"""

    @Test
    fun `a server without mark reviewed answers null, and a refusal is thrown`() =
        runTest {
            val id = UUID.randomUUID()
            assertNull(InboxApi(transport(404, missing)).markReviewed(id, 3))
            val refused = runCatching { InboxApi(transport(400, """{"code":"P0001","hint":"stale_version"}""")).markReviewed(id, 3) }
            assertTrue(refused.exceptionOrNull() is InboxApiError)
            assertTrue(calls.first().startsWith("inbox_mark_reviewed "))
        }

    @Test
    fun `learned filing is read and set, and an older server has none`() =
        runTest {
            assertNull(InboxSettingsApi(transport(404, missing)).learnedFiling())
            assertEquals(false, InboxSettingsApi(transport(200, """{"learned_filing":false}""")).setLearnedFiling(false))
            assertEquals("""inbox_set_learned_filing {"p_on":false}""", calls.last())
            val bad = runCatching { InboxSettingsApi(transport(200, "{}")).learnedFiling() }
            assertEquals(InboxApiError.Malformed, bad.exceptionOrNull())
        }
}

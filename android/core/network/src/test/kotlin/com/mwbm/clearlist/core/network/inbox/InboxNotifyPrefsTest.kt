package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS InboxNotifyTests (InboxNotifyTests.swift): the preference answer and the two RPC calls Settings' toggles make. */
class InboxNotifyPrefsTest {
    private class FakeTransport : InboxTransport {
        val calls = ArrayList<Pair<String, JsonObject>>()
        var prefs =
            mutableMapOf<String, Any>(
                "digest" to false,
                "digest_time" to "08:00",
                "time_zone" to "Europe/London",
                "urgent_alerts" to true,
            )
        var status = 200

        override suspend fun rpc(
            name: String,
            body: JsonObject,
        ): HttpResponse {
            calls += name to body
            if (status != 200) return HttpResponse(status, """{"hint":"invalid_request"}""")
            if (name == "inbox_set_notify_prefs") {
                val patch = body["p_prefs"] as JsonObject
                for ((key, value) in patch) {
                    val primitive = value as JsonPrimitive
                    prefs[key] = if (primitive.isString) primitive.content else primitive.content.toBoolean()
                }
            }
            val json =
                buildJsonObject {
                    for ((key, value) in prefs) if (value is Boolean) put(key, value) else put(key, value as String)
                }
            return HttpResponse(200, json.toString())
        }
    }

    @Test
    fun `reads the preferences the server answers`() {
        val prefs =
            assertNotNull(
                InboxNotifyPrefs.parse(
                    """{"digest":true,"digest_time":"07:45","time_zone":"Europe/London","time_zone_source":"set","urgent_alerts":false,"next_digest_at":null}""",
                ),
            )
        assertTrue(prefs.digest && prefs.digestTime == "07:45" && !prefs.urgentAlerts && prefs.timeZone == "Europe/London")
        // Defaults when a key is missing or wrong: the digest off, 08:00, urgent alerts on.
        val bare = assertNotNull(InboxNotifyPrefs.parse("""{"digest_time":"25:00"}"""))
        assertTrue(!bare.digest && bare.digestTime == "08:00" && bare.urgentAlerts)
        assertNull(InboxNotifyPrefs.parse("[]"))
        assertEquals("07:05", InboxNotifyPrefs.text(7, 5))
        assertTrue(InboxNotifyPrefs.parseTime("7:05") == null && InboxNotifyPrefs.parseTime("23:59")?.first == 23)
    }

    @Test
    fun `the toggles call the preference RPCs`() =
        runBlocking {
            val server = FakeTransport()
            val model = InboxNotifyModel(InboxNotifyApi(server))
            model.load()
            assertTrue(model.isLoaded && !model.prefs.digest && model.prefs.urgentAlerts)
            model.setDigest(true)
            model.setDigestTime(7, 30)
            model.setUrgentAlerts(false)
            assertEquals(
                listOf("inbox_get_notify_prefs", "inbox_set_notify_prefs", "inbox_set_notify_prefs", "inbox_set_notify_prefs"),
                server.calls.map { it.first },
            )
            assertEquals(buildJsonObject { put("digest", true) }, server.calls[1].second["p_prefs"])
            assertEquals(buildJsonObject { put("digest_time", "07:30") }, server.calls[2].second["p_prefs"])
            assertEquals(buildJsonObject { put("urgent_alerts", false) }, server.calls[3].second["p_prefs"])
            assertTrue(model.prefs.digest && model.prefs.digestTime == "07:30" && !model.prefs.urgentAlerts)
            assertNull(model.message)
        }

    @Test
    fun `a refused save keeps the old values and says so`() =
        runBlocking {
            val server = FakeTransport()
            val model = InboxNotifyModel(InboxNotifyApi(server))
            model.load()
            server.status = 400
            model.setDigest(true)
            assertFalse(model.prefs.digest)
            assertEquals("ClearList couldn't save that. Check your connection and try again.", model.message)
            assertFalse(model.isSaving)
        }
}

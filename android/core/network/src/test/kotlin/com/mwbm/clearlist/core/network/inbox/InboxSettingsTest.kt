package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS InboxSheetModelTests' settings cases and InboxExportTests' InboxRetentionSettingTests (ServicesInboxSettings.swift). */
class InboxSettingsTest {
    private fun settingsJson(
        smart: Boolean = false,
        lane: String = "instant",
        auto: Boolean = false,
        consent: Boolean = false,
        ingest: Boolean = true,
        retention: Int? = null,
    ): String =
        buildJsonObject {
            put("smart_filing", smart)
            put("default_lane", lane)
            put("auto_file", auto)
            if (retention != null) put("retention_days", retention)
            putJsonObject("consent") {
                put("given", consent)
                put("current_version", 2)
            }
            putJsonObject("flags") {
                put("ingest", ingest)
                put("ai", true)
                put("auto_file", true)
            }
        }.toString()

    private fun api(answer: suspend (name: String, body: JsonObject) -> HttpResponse) =
        InboxSettingsApi(InboxTransport { name, body -> answer(name, body) })

    @Test
    fun `settings read with safe defaults`() {
        val value = assertNotNull(InboxSettings.parse(settingsJson()))
        assertTrue(!value.smartFiling && !value.autoFile && !value.consentGiven)
        assertTrue(value.defaultLane == "instant" && value.consentCurrentVersion == 2 && value.ingestAvailable)
        val empty = assertNotNull(InboxSettings.parse("{}"))
        assertTrue(!empty.smartFiling && !empty.autoFile && empty.defaultLane == "instant")
        assertNull(InboxSettings.parse("[]"))
        assertEquals("instant", assertNotNull(InboxSettings.parse(settingsJson(lane = "weekly"))).defaultLane)
    }

    @Test
    fun `the first switch on records consent before turning filing on and the device follows`() =
        runBlocking {
            val calls = ArrayList<String>()
            var smart = false
            var consent = false
            val settings =
                api { name, body ->
                    calls += name
                    if (name == "inbox_grant_consent") {
                        assertEquals(2, (body["p_version"] as JsonPrimitive).intOrNull)
                        consent = true
                    }
                    if (name == "inbox_set_settings") {
                        smart = ((body["p_settings"] as JsonObject)["smart_filing"] as? JsonPrimitive)?.booleanOrNull ?: smart
                    }
                    HttpResponse(200, settingsJson(smart = smart, consent = consent))
                }
            val device = ArrayList<Boolean>()
            val model = InboxSettingsModel(settings) { device += it }
            model.load()
            assertTrue(!model.settings.smartFiling && model.isLoaded)
            model.agreeAndEnable()
            assertEquals(listOf("inbox_get_settings", "inbox_grant_consent", "inbox_set_settings"), calls)
            assertTrue(model.settings.smartFiling && model.settings.consentGiven)
            // iOS's test expects [false, true, true], but its own fake answers the consent call with smart_filing still false, and so does its
            // model (`adopt` after each answer): the device is told false, false, then true. See docs/IOS_RECOMMENDED_CHANGES.md 3.13.
            assertEquals(listOf(false, false, true), device)
            assertNull(model.message)
        }

    @Test
    fun `withdrawing consent turns filing off here`() =
        runBlocking {
            var smart = true
            var consent = true
            val settings =
                api { name, body ->
                    if (name == "inbox_revoke_consent") consent = false
                    if (name == "inbox_set_settings") {
                        smart = ((body["p_settings"] as JsonObject)["smart_filing"] as? JsonPrimitive)?.booleanOrNull ?: smart
                    }
                    HttpResponse(200, settingsJson(smart = smart, consent = consent))
                }
            var device = true
            val model = InboxSettingsModel(settings) { device = it }
            model.load()
            model.withdrawConsent()
            assertTrue(!model.settings.consentGiven && !model.settings.smartFiling)
            assertFalse(device)
        }

    @Test
    fun `a failed save keeps the old setting and says so`() =
        runBlocking {
            val settings =
                api { name, _ ->
                    if (name ==
                        "inbox_get_settings"
                    ) {
                        HttpResponse(200, settingsJson(auto = false))
                    } else {
                        HttpResponse(500, "")
                    }
                }
            val model = InboxSettingsModel(settings)
            model.load()
            model.setAutoFile(true)
            assertFalse(model.settings.autoFile)
            assertTrue(model.message != null)
        }

    @Test
    fun `auto filing is off until the server says otherwise`() =
        runBlocking {
            val model = InboxSettingsModel(api { _, _ -> HttpResponse(200, settingsJson(smart = true, consent = true)) })
            model.load()
            assertFalse(model.settings.autoFile)
        }

    @Test
    fun `retention reads as thirty days until the server says otherwise`() {
        assertEquals(30, assertNotNull(InboxSettings.parse(settingsJson())).retentionDays)
        assertEquals(90, assertNotNull(InboxSettings.parse(settingsJson(retention = 90))).retentionDays)
        assertEquals(0, assertNotNull(InboxSettings.parse(settingsJson(retention = 0))).retentionDays)
        assertEquals(30, assertNotNull(InboxSettings.parse(settingsJson(retention = 45))).retentionDays)
    }

    @Test
    fun `choosing a retention saves it through set settings`() =
        runBlocking {
            var server = 30
            val bodies = ArrayList<JsonObject>()
            val settings =
                api { name, body ->
                    if (name == "inbox_set_settings") {
                        val patch = body["p_settings"] as JsonObject
                        bodies += patch
                        server = (patch["retention_days"] as? JsonPrimitive)?.intOrNull ?: server
                    }
                    HttpResponse(200, settingsJson(retention = server))
                }
            val model = InboxSettingsModel(settings)
            model.load()
            model.setRetention(0)
            assertEquals(0, model.settings.retentionDays)
            model.setRetention(90)
            assertEquals(90, model.settings.retentionDays)
            model.setRetention(14)
            assertTrue(bodies.size == 2 && bodies.all { it.keys == setOf("retention_days") })
        }

    @Test
    fun `a failed retention save keeps the old choice`() =
        runBlocking {
            val settings =
                api { name, _ ->
                    if (name ==
                        "inbox_get_settings"
                    ) {
                        HttpResponse(200, settingsJson(retention = 30))
                    } else {
                        HttpResponse(500, "")
                    }
                }
            val model = InboxSettingsModel(settings)
            model.load()
            model.setRetention(90)
            assertTrue(model.settings.retentionDays == 30 && model.message != null)
        }

    @Test
    fun `only the keys named are sent and the lane is checked first`() =
        runBlocking {
            val bodies = ArrayList<JsonObject>()
            val settings =
                api { _, body ->
                    bodies += body
                    HttpResponse(200, settingsJson())
                }
            val model = InboxSettingsModel(settings)
            model.setDefaultLane("weekly")
            assertTrue(bodies.isEmpty())
            model.setDefaultLane("overnight")
            assertEquals(
                JsonObject(mapOf("p_settings" to JsonObject(mapOf("default_lane" to JsonPrimitive("overnight"))))),
                bodies.single(),
            )
        }

    @Test
    fun `without a consent version the switch says it is not available`() =
        runBlocking {
            val model = InboxSettingsModel(api { _, _ -> HttpResponse(200, "{}") })
            model.load()
            model.agreeAndEnable()
            assertEquals(InboxSettingsModel.UNAVAILABLE, model.message)
        }
}

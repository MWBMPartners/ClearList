package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a sealed FCM message posts (docs/gdpr/PUSH_E2E.md section 5.2), over the shared vectors: an opened list alert routes to
 * its list, bill or payment as today's plaintext alert does; an Smart Inbox one keeps its count; one that won't open is
 * generic, and a tap opens the inbox (inbox) or the app (list).
 */
class SealedPushTest {
    private val vectors by lazy {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "supabase/tests/push-e2e-vectors.json").exists()) dir = dir.parentFile
        Json
            .parseToJsonElement(
                File(dir ?: error("push-e2e-vectors.json not found"), "supabase/tests/push-e2e-vectors.json").readText(),
            ).jsonObject
    }

    private fun vector(index: Int) = vectors.getValue("vectors").jsonArray[index].jsonObject

    private fun fcm(index: Int): Map<String, String> =
        vector(index).getValue("fcm_data").jsonObject.mapValues {
            it.value.jsonPrimitive.content
        }

    private fun keyFor(index: Int): (String) -> ByteArray? {
        val key = Base64.getDecoder().decode(vector(index).getValue("key").jsonPrimitive.content)
        return { kid -> key.takeIf { vector(index).getValue("kid").jsonPrimitive.content == kid } }
    }

    @Test
    fun `only a message with a version is sealed`() {
        assertTrue(SealedPushAlert.isSealed(fcm(0)))
        assertFalse(SealedPushAlert.isSealed(mapOf("listID" to UUID.randomUUID().toString())))
    }

    @Test
    fun `an opened list alert is today's alert and routes to its list`() {
        val alert = assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(fcm(0), keyFor(0)))
        assertEquals("🛒 Weekly shop", alert.push.title)
        assertEquals("Siobhán ticked off Milk, Bread and Eggs", alert.push.body)
        assertEquals(UUID.fromString("3f0c9a1e-5b2d-4e7f-9a81-6c4d2e1f0b37"), alert.push.listId)
        assertNull(alert.push.billId)
    }

    @Test
    fun `an opened bill alert names its bill`() {
        val alert = assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(fcm(1), keyFor(1)))
        assertEquals("🍽️ Dinner", alert.push.title)
        assertEquals("Sam scanned a receipt at Dishoom — pick what you had", alert.push.body)
        assertEquals(UUID.fromString("9c8b7a6d-5e4f-4321-8fed-cba987654321"), alert.push.billId)
    }

    @Test
    fun `an opened settlement alert names its payment`() {
        val alert = assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(fcm(2), keyFor(2)))
        assertEquals(UUID.fromString("11112222-3333-4444-8555-666677778888"), alert.push.settlementId)
    }

    @Test
    fun `an opened inbox alert keeps its route and count`() {
        val alert = assertIs<SealedPushAlert.Inbox>(SealedPushAlert.resolve(fcm(3), keyFor(3)))
        assertFalse(alert.generic)
        assertEquals(InboxNotifyRoute("urgent", "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"), alert.route)
        assertEquals(1, alert.count)
    }

    @Test
    fun `an envelope that won't open still opens the inbox or the app`() {
        // No key: the generic alert, whose tap opens the inbox (inbox) or just the app (list).
        val inbox = assertIs<SealedPushAlert.Inbox>(SealedPushAlert.resolve(fcm(3)) { null })
        assertTrue(inbox.generic)
        assertEquals(InboxNotifyRoute("digest", null), inbox.route)
        assertNull(inbox.count)
        val list = assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(fcm(0)) { null })
        assertEquals("ClearList", list.push.title)
        assertEquals("New activity", list.push.body)
        assertNull(list.push.listId)
        // A tampered one is the same.
        val tampered = fcm(1) + ("c" to fcm(1).getValue("c").reversed())
        assertEquals("New activity", assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(tampered, keyFor(1))).push.body)
    }
}

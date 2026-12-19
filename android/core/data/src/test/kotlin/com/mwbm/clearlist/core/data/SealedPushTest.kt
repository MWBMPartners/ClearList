package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.sync.PushE2E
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

    // Category `live` (PUSH_E2E.md section 3.9): sealed here with the algorithm of section 2, as the server seals it.

    private val key = ByteArray(32) { (it * 7 + 3).toByte() }
    private val listA = "11111111-1111-4111-8111-111111111111"
    private val listB = "22222222-2222-4222-8222-222222222222"

    private fun seal(
        cat: String,
        plaintext: String,
        id: String = "live-1",
        aadCat: String = cat,
    ): Map<String, String> {
        val nonce = ByteArray(12) { it.toByte() }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, nonce),
        )
        cipher.updateAAD("clearlist-push:1:$aadCat:$id".toByteArray())
        val encoder = Base64.getEncoder()
        return mapOf(
            "v" to "1",
            "kid" to PushE2E.kid(key),
            "cat" to cat,
            "id" to id,
            "n" to encoder.encodeToString(nonce),
            "c" to encoder.encodeToString(cipher.doFinal(plaintext.toByteArray())),
        )
    }

    private fun liveJson(
        checked: String = "7",
        total: String = "12",
        lists: String = "$listA,$listB",
        live: String = "shopping",
    ) = """{"title":"","body":"","thread":"live","data":{"live":"$live","listIDs":"$lists","checked":"$checked","total":"$total"}}"""

    private val held: (String) -> ByteArray? = { kid -> key.takeIf { kid == PushE2E.kid(key) } }

    @Test
    fun `a live envelope opens to counts and the lists to pull, and is never an alert`() {
        val alert = assertIs<SealedPushAlert.Live>(SealedPushAlert.resolve(seal("live", liveJson()), held))
        assertEquals(7, alert.checked)
        assertEquals(12, alert.total)
        assertEquals(listOf(UUID.fromString(listA), UUID.fromString(listB)), alert.listIds)
        assertTrue(SealedPushAlert.isSealed(seal("live", liveJson())))
    }

    @Test
    fun `a live envelope that won't open is dropped, never a generic alert`() {
        // No key, a tampered tag, or an unknown key id.
        assertEquals(SealedPushAlert.Dropped, SealedPushAlert.resolve(seal("live", liveJson())) { null })
        val tampered = seal("live", liveJson()).let { it + ("c" to it.getValue("c").reversed()) }
        assertEquals(SealedPushAlert.Dropped, SealedPushAlert.resolve(tampered, held))
        assertEquals(SealedPushAlert.Dropped, SealedPushAlert.resolve(seal("live", liveJson()) + ("kid" to "00000000"), held))
    }

    @Test
    fun `the category is bound, so a live envelope relabelled as a list alert fails, and the reverse`() {
        val relabelled = seal("live", liveJson()) + ("cat" to "list")
        val alert = assertIs<SealedPushAlert.List>(SealedPushAlert.resolve(relabelled, held))
        assertEquals("ClearList", alert.push.title)
        assertEquals("New activity", alert.push.body)
        assertEquals(SealedPushAlert.Dropped, SealedPushAlert.resolve(seal("list", liveJson()) + ("cat" to "live"), held))
    }

    @Test
    fun `a live envelope with counts that make no sense is dropped`() {
        for (bad in listOf(
            liveJson(checked = "x"),
            liveJson(total = "-1"),
            liveJson(checked = "9", total = "3"),
            liveJson(live = "trip"),
        )) {
            assertEquals(SealedPushAlert.Dropped, SealedPushAlert.resolve(seal("live", bad), held), bad)
        }
        val noLists = assertIs<SealedPushAlert.Live>(SealedPushAlert.resolve(seal("live", liveJson(lists = "")), held))
        assertTrue(noLists.listIds.isEmpty())
        val oneBad = assertIs<SealedPushAlert.Live>(SealedPushAlert.resolve(seal("live", liveJson(lists = "nope,$listA")), held))
        assertEquals(listOf(UUID.fromString(listA)), oneBad.listIds)
    }
}

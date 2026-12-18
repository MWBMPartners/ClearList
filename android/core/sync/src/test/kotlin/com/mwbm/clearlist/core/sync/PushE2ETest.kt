package com.mwbm.clearlist.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end sealed push alerts (docs/gdpr/PUSH_E2E.md section 5): the shared vectors, `supabase/tests/push-e2e-vectors.json`,
 * read from the repository (never copied), and the key ring's rotation. Ports of iOS PushE2ETests.
 */
class PushE2ETest {
    private val root: JsonObject by lazy {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "supabase/tests/push-e2e-vectors.json").exists()) dir = dir.parentFile
        val file =
            dir?.let { File(it, "supabase/tests/push-e2e-vectors.json") } ?: error("push-e2e-vectors.json not found above the test folder")
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun rows(name: String): JsonArray = root.getValue(name).jsonArray

    /** An envelope as FCM carries it: every value text (APNs's `v` is a number). */
    private fun fcm(envelope: JsonObject): Map<String, String> = envelope.mapValues { it.value.jsonPrimitive.content }

    private fun keys(keys: List<String>): (String) -> ByteArray? {
        val byKid = keys.map { Base64.getDecoder().decode(it) }.associateBy { PushE2E.kid(it) }
        return { byKid[it] }
    }

    private fun assertAlert(
        row: JsonObject,
        opened: PushE2E.Opened?,
        name: String,
    ) {
        val alert = row.getValue("alert").jsonObject
        assertNotNull(opened, name)
        assertEquals(alert.getValue("title").jsonPrimitive.content, opened.title, name)
        assertEquals(alert.getValue("body").jsonPrimitive.content, opened.body, name)
        assertEquals(alert["thread"]?.jsonPrimitive?.content, opened.thread, name)
        assertEquals(alert.getValue("data").jsonObject.mapValues { it.value.jsonPrimitive.content }, opened.data, name)
    }

    @Test
    fun `every vector opens to its alert`() {
        assertEquals(5, rows("vectors").size)
        for (element in rows("vectors")) {
            val row = element.jsonObject
            val name = row.getValue("name").jsonPrimitive.content
            val key = row.getValue("key").jsonPrimitive.content
            assertEquals(row.getValue("kid").jsonPrimitive.content, PushE2E.kid(Base64.getDecoder().decode(key)), "$name kid")
            // The FCM data map, and the APNs envelope with its numeric version made text.
            assertAlert(row, PushE2E.open(fcm(row.getValue("fcm_data").jsonObject), keys(listOf(key))), "$name fcm")
            assertAlert(row, PushE2E.open(fcm(row.getValue("envelope").jsonObject), keys(listOf(key))), name)
        }
    }

    @Test
    fun `every failure gives nothing`() {
        assertTrue(rows("failures").isNotEmpty())
        for (element in rows("failures")) {
            val row = element.jsonObject
            val opened =
                PushE2E.open(
                    fcm(row.getValue("envelope").jsonObject),
                    keys(row.getValue("keys").jsonArray.map { it.jsonPrimitive.content }),
                )
            assertNull(opened, row.getValue("name").jsonPrimitive.content)
        }
    }

    @Test
    fun `a superseded key still opens the alert`() {
        val rotation = root.getValue("rotation").jsonObject
        val held = rotation.getValue("keys").jsonArray.map { it.jsonPrimitive.content }
        val envelope = fcm(rotation.getValue("envelope").jsonObject)
        assertAlert(rotation, PushE2E.open(envelope, keys(held)), "rotation")
        // Without the older key it can't.
        assertNull(PushE2E.open(envelope, keys(held.take(1))))
    }

    @Test
    fun `fields that are missing or not text open nothing`() {
        val row = rows("vectors")[0].jsonObject
        val key = row.getValue("key").jsonPrimitive.content
        val good = fcm(row.getValue("fcm_data").jsonObject)
        for (field in listOf("v", "kid", "cat", "id", "n", "c")) {
            assertNull(PushE2E.open(good - field, keys(listOf(key))), field)
        }
        assertNull(PushE2E.open(good + ("c" to "not base64!"), keys(listOf(key))))
        assertNull(PushE2E.open(good + ("c" to "AAAA"), keys(listOf(key))), "shorter than a tag")
        assertNotNull(PushE2E.open(good, keys(listOf(key))))
    }

    // The key ring

    private class Clock(
        var now: Long = 1_800_000_000_000L,
    ) : () -> Long {
        override fun invoke(): Long = now
    }

    private val day = 24L * 3600 * 1000

    @Test
    fun `a key is made once and sent again until it is due`() {
        val clock = Clock()
        val ring = PushKeyRing(InMemoryPushKeyVault(), clock, SecureRandom())
        val first = assertNotNull(ring.keyForRegistration(force = false, scope = "a"))
        assertEquals(32, Base64.getDecoder().decode(first).size)
        clock.now += day
        assertEquals(first, ring.keyForRegistration(force = false, scope = "a"))
        assertEquals(1, ring.kids().size)
        assertContentEquals(Base64.getDecoder().decode(first), ring.key(ring.kids().single()))
        assertNull(ring.key("00000000"))
    }

    @Test
    fun `a new token another account or thirty days make a new key and the old one stays seven days`() {
        val clock = Clock()
        val t0 = clock.now
        val ring = PushKeyRing(InMemoryPushKeyVault(), clock, SecureRandom())
        val k1 = assertNotNull(ring.keyForRegistration(force = false, scope = "a"))
        clock.now = t0 + day
        val k2 = assertNotNull(ring.keyForRegistration(force = true, scope = "a"))
        assertNotEquals(k1, k2)
        clock.now = t0 + 2 * day
        val k3 = assertNotNull(ring.keyForRegistration(force = false, scope = "b"))
        assertNotEquals(k2, k3)
        assertEquals(3, ring.kids().size)
        clock.now = t0 + 33 * day
        val k4 = assertNotNull(ring.keyForRegistration(force = false, scope = "b"))
        assertNotEquals(k3, k4)

        // k1 and k2 were superseded more than 7 days ago; k3 just now.
        fun kept() = ring.kids().map { PushE2E.kid(ring.key(it)!!) }.toSet()
        val kid = { key: String -> PushE2E.kid(Base64.getDecoder().decode(key)) }
        assertEquals(setOf(kid(k3), kid(k4)), kept())
        assertEquals(kid(k4), ring.kids().first(), "the current key comes first")
        clock.now = t0 + 41 * day
        assertEquals(k4, ring.keyForRegistration(force = false, scope = "b"))
        assertEquals(setOf(kid(k4)), kept())
    }

    @Test
    fun `deleting everything leaves no key`() {
        val ring = PushKeyRing(InMemoryPushKeyVault())
        ring.keyForRegistration(force = false, scope = "a")
        ring.keyForRegistration(force = true, scope = "a")
        assertEquals(2, ring.kids().size)
        ring.deleteAll()
        assertTrue(ring.kids().isEmpty())
    }

    @Test
    fun `the rotation rule`() {
        val now = 1_800_000_000_000L
        val current = PushKeyRecord("630dcd29", ByteArray(32), now - 29 * day, null, "a")
        assertFalse(PushKeyRing.shouldRotate(current, force = false, scope = "a", now = now))
        assertTrue(PushKeyRing.shouldRotate(null, force = false, scope = "a", now = now))
        assertTrue(PushKeyRing.shouldRotate(current, force = true, scope = "a", now = now))
        assertTrue(PushKeyRing.shouldRotate(current, force = false, scope = "b", now = now))
        assertTrue(PushKeyRing.shouldRotate(current, force = false, scope = "a", now = now + 2 * day))
    }

    @Test
    fun `a vault that can't be written keeps the current key and one that can't be read sends none`() {
        class Broken(
            var failWrites: Boolean = false,
            var failReads: Boolean = false,
        ) : PushKeyVault {
            val inner = InMemoryPushKeyVault()

            override fun readAll(): List<PushKeyRecord> = if (failReads) throw java.io.IOException("keystore") else inner.readAll()

            override fun writeAll(records: List<PushKeyRecord>) =
                if (failWrites) throw java.io.IOException("disk") else inner.writeAll(records)
        }
        val vault = Broken()
        val ring = PushKeyRing(vault)
        val first = ring.keyForRegistration(force = false, scope = "a")
        vault.failWrites = true
        assertEquals(first, ring.keyForRegistration(force = true, scope = "a"))
        vault.failReads = true
        assertNull(ring.keyForRegistration(force = false, scope = "a"))
        assertNull(ring.key("630dcd29"))
    }
}

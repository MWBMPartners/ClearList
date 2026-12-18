package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.network.InMemoryInboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxFakeServer
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.InboxRequest
import com.mwbm.clearlist.core.network.inbox.InboxResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS InboxCaptureKeyRegistrationTests (InboxStoreTests.swift) under the same names: a key is registered on sign-in and
 * again when the uploader flagged a 401, in the order register, save, clear the flag, drain; sign-out revokes it and forgets it.
 */
class InboxCaptureKeyRegistrationTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private inner class Rig {
        val server = InboxFakeServer()
        val keys = InMemoryInboxCaptureKeyStore()
        val prefs = InMemoryPreferenceStore()
        val flag = InboxCaptureKeyFlag(prefs)
        val device: UUID = UUID.randomUUID()
        val outbox = InboxOutbox(createTempDirectory("inbox-key").toFile().also { roots.add(it) })
        val drains = ArrayList<String>()

        fun manager(
            drain: suspend (String) -> Unit = {
                drains += it
            },
        ) = InboxCaptureKeyManager(InboxApi(server), keys, flag, { device }, "Android", drain)

        fun uploader() = InboxUploader(outbox, keys, InboxHttp { _: InboxRequest -> InboxResponse(202, "{}", null) }, prefs)
    }

    @Test
    fun `a flagged key is replaced and the outbox drains afterwards`() =
        runBlocking {
            val rig = Rig()
            val scope = "alice"
            rig.keys.save(InboxCaptureKey("old-key", "old-secret"), scope)
            rig.flag.set(scope)
            // The real uploader, on an empty outbox, refuses to send while the flag stands.
            val uploader = rig.uploader()
            assertEquals(InboxDrainReport.Skip.NEEDS_REGISTRATION, uploader.drain(scope).skipped)

            var atDrain: Pair<String?, Boolean>? = null
            val manager =
                rig.manager { account ->
                    atDrain = rig.keys.load(account)?.keyId to rig.flag.isFlagged(account)
                    uploader.drain(account)
                }
            assertEquals(InboxCaptureKeyManager.Result.Registered, manager.ensureRegistered(scope))
            assertEquals(1, rig.server.registrations)
            // Order: registered, saved, flag cleared, then drained.
            val drained = assertNotNull(atDrain)
            assertTrue(drained.first != null && drained.first != "old-key" && !drained.second)
            assertEquals(drained.first, rig.keys.load(scope)?.keyId)
            assertFalse(rig.flag.isFlagged(scope))
            assertNull(uploader.drain(scope).skipped)
            val sent = rig.server.bodies("inbox_register_capture_key").first()
            assertEquals("android", sent["p_platform"]?.jsonPrimitive?.content)
            assertEquals(rig.device.toString(), sent["p_device_id"]?.jsonPrimitive?.content)
        }

    @Test
    fun `a stored unflagged key is left alone`() =
        runBlocking {
            val rig = Rig()
            rig.keys.save(InboxCaptureKey("k", "s"), "alice")
            assertEquals(InboxCaptureKeyManager.Result.AlreadyRegistered, rig.manager().ensureRegistered("alice"))
            assertEquals(0, rig.server.registrations)
        }

    @Test
    fun `signing in without a key registers one and guest never`() =
        runBlocking {
            val rig = Rig()
            val manager = rig.manager()
            assertEquals(InboxCaptureKeyManager.Result.AlreadyRegistered, manager.ensureRegistered("guest"))
            assertEquals(0, rig.server.registrations)
            assertEquals(InboxCaptureKeyManager.Result.Registered, manager.ensureRegistered("alice"))
            assertNotNull(rig.keys.load("alice"))
            assertEquals(listOf("alice"), rig.drains)
        }

    @Test
    fun `a failed registration leaves the flag and the old key`() =
        runBlocking {
            val rig = Rig()
            rig.keys.save(InboxCaptureKey("old", "s"), "alice")
            rig.flag.set("alice")
            rig.server.failures["inbox_register_capture_key"] = 503 to "{}"
            val result = rig.manager().ensureRegistered("alice")
            assertEquals(InboxCaptureKeyManager.Result.Failed(InboxApiError.Server(503)), result)
            assertTrue(rig.flag.isFlagged("alice"))
            assertEquals("old", rig.keys.load("alice")?.keyId)
            assertTrue(rig.drains.isEmpty())
        }

    @Test
    fun `signing out revokes the key and forgets it`() =
        runBlocking {
            val rig = Rig()
            val keyId = UUID.randomUUID().toString()
            rig.keys.save(InboxCaptureKey(keyId, "s"), "alice")
            rig.flag.set("alice")
            rig.manager().revoke("alice")
            assertEquals(listOf(keyId), rig.server.revoked)
            assertNull(rig.keys.load("alice"))
            assertFalse(rig.flag.isFlagged("alice"))
        }

    @Test
    fun `a key is forgotten even when the server cannot be reached to revoke it`() =
        runBlocking {
            val rig = Rig()
            rig.keys.save(InboxCaptureKey(UUID.randomUUID().toString(), "s"), "alice")
            rig.server.failures["inbox_revoke_capture_key"] = 503 to "{}"
            rig.manager().revoke("alice")
            assertNull(rig.keys.load("alice"))
        }

    @Test
    fun `a registration whose token cannot be split fails and keeps the old key`() =
        runBlocking {
            val rig = Rig()
            rig.keys.save(InboxCaptureKey("old", "s"), "alice")
            rig.flag.set("alice")
            rig.server.failures["inbox_register_capture_key"] = 200 to """{"key_id":"k","token":"nodothere"}"""
            assertEquals(InboxCaptureKeyManager.Result.Failed(InboxApiError.Malformed), rig.manager().ensureRegistered("alice"))
            assertNotEquals(null, rig.keys.load("alice"))
            assertTrue(rig.flag.isFlagged("alice"))
        }

    // P1-L5: a key only once smart filing is on, or while a capture waits.
    @Test
    fun `no key is registered while smart filing is off and nothing waits`() =
        runBlocking {
            val rig = Rig()
            val manager =
                InboxCaptureKeyManager(InboxApi(rig.server), rig.keys, rig.flag, { rig.device }, "Android", {}, wanted = { false })
            assertEquals(InboxCaptureKeyManager.Result.NotWanted, manager.ensureRegistered("alice"))
            assertEquals(0, rig.server.registrations)
            assertNull(rig.keys.load("alice"))
        }

    @Test
    fun `a key is registered once the account wants one`() =
        runBlocking {
            val rig = Rig()
            var on = false
            val manager = InboxCaptureKeyManager(InboxApi(rig.server), rig.keys, rig.flag, { rig.device }, "Android", {}, wanted = { on })
            assertEquals(InboxCaptureKeyManager.Result.NotWanted, manager.ensureRegistered("alice"))
            on = true
            assertEquals(InboxCaptureKeyManager.Result.Registered, manager.ensureRegistered("alice"))
            assertNotNull(rig.keys.load("alice"))
        }
}

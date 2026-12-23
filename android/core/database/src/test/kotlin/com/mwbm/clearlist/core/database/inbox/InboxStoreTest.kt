package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxCaptureKeyFlag
import com.mwbm.clearlist.core.data.inbox.InboxCaptureKeyManager
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.network.InMemoryInboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory

/**
 * The Smart Inbox store (iOS InboxStoreTests, ClearlistTests/InboxStoreTests.swift, under the same names) against the fake device
 * RPCs: the cursor loop and upsert by id, outbox reconciliation, the unresolved count, stale-version refetch, an account change
 * mid-poll, a relaunch, and what sign-out and deletion leave behind.
 */
@RunWith(AndroidJUnit4::class)
class InboxStoreTest {
    private val phones = mutableListOf<InboxPhone>()
    private val roots = mutableListOf<File>()

    @After
    fun close() {
        phones.forEach { it.db.close() }
        roots.forEach { it.deleteRecursively() }
    }

    private fun directory(name: String): File = createTempDirectory(name).toFile().also { roots += it }

    private inner class Rig(
        scope: TestScope,
        pageSize: Int = 100,
        keys: InboxCaptureKeyManager? = null,
        clearSwitch: suspend () -> Unit = {},
        stop: suspend (String) -> Unit = {},
        sent: MutableList<String>? = null,
    ) {
        val phone = InboxPhone(scope).also { phones += it }
        val outbox = InboxOutbox(directory("inbox-box"))
        val cache = directory("inbox-cache")
        val store =
            InboxStore(
                phone.api,
                { phone.account },
                phone.applier,
                { outbox },
                cache,
                phone.prefs,
                keys,
                pageSize,
                drain = { sent?.add(it) },
                clearSmartFiling = clearSwitch,
                cancelUploads = stop,
            )
    }

    private fun link() = obj("new_ids" to obj("item" to uuidString()), "url" to text("https://example.com/a"))

    // S1-L7: sign-out (normal or forced) and account deletion leave nothing of the account behind.
    @Test
    fun `forgetting an account clears its outbox cache and capture key`() =
        runTest {
            val keystore = InMemoryInboxCaptureKeyStore()
            val flag =
                InboxCaptureKeyFlag(
                    com.mwbm.clearlist.core.sync
                        .InMemoryPreferenceStore(),
                )
            val phoneForKeys = InboxPhone(this).also { phones += it }
            val keys = InboxCaptureKeyManager(phoneForKeys.api, keystore, flag, { UUID.randomUUID() }, "Android", {})
            val rig = Rig(this, keys = keys)
            keystore.save(InboxCaptureKey("k1", "s"), ALICE)
            keystore.save(InboxCaptureKey("k2", "s"), BOB)
            flag.set(ALICE)
            rig.outbox.enqueueText("shared text", ALICE, UUID.randomUUID())
            rig.outbox.enqueueText("bob's text", BOB, UUID.randomUUID())
            rig.phone.server.addImport("queued")
            rig.store.refresh()
            assertTrue(
                rig.cache
                    .list()
                    .orEmpty()
                    .isNotEmpty(),
            )

            rig.store.forget(ALICE)

            assertTrue(rig.outbox.items(ALICE).isEmpty())
            assertTrue(keystore.load(ALICE) == null && !flag.isFlagged(ALICE))
            assertTrue(
                rig.cache
                    .list()
                    .orEmpty()
                    .isEmpty(),
            )
            // Another account's data is not touched.
            assertEquals(1, rig.outbox.items(BOB).size)
            assertNotNull(keystore.load(BOB))
        }

    /** Every note the inbox keeps under an account's name, read from its sources, so a new one can't be left out. */
    @Test
    fun `forgetting an account removes every note kept under its name`() =
        runTest {
            val rig = Rig(this)
            val sources = File("../data/src/main/kotlin/com/mwbm/clearlist/core/data/inbox").listFiles().orEmpty()
            val perAccount = Regex(""""(clearlist\.[A-Za-z.]+\.)\$(?:scope|account)"""")
            val names = sources.flatMap { file -> perAccount.findAll(file.readText()).map { it.groupValues[1] } }.toSet()
            assertTrue("the notes were found: $names", "clearlist.inbox.reconcileReports." in names && names.size >= 13)
            for (name in names) for (account in listOf(ALICE, BOB)) rig.phone.prefs.putString(name + account, "{}")

            rig.store.forget(ALICE)

            assertEquals(emptyList<String>(), names.filter { rig.phone.prefs.getString(it + ALICE) != null })
            assertEquals("another account's stay", emptyList<String>(), names.filter { rig.phone.prefs.getString(it + BOB) == null })
        }

    // S2-22 (P1-L3): iOS forgettingAnAccountStopsItsUploadsInFlight.
    @Test
    fun `forgetting an account stops its uploads in flight`() =
        runTest {
            val stopped = ArrayList<String>()
            val rig = Rig(this, stop = { stopped += it })
            rig.store.forget(ALICE)
            rig.store.stopCurrentUploads()
            assertEquals(listOf(ALICE, ALICE), stopped)
        }

    // P1-M2 (S2-18; iOS InboxStoreTests): the switch is the signed-in account's opt-in, so an account that leaves turns it off.
    @Test
    fun `forgetting an account turns the device switch off unless it stays signed in`() =
        runTest {
            var switch = true
            val rig = Rig(this, clearSwitch = { switch = false })
            rig.store.forget(ALICE, keepSwitch = true)
            assertTrue(switch)
            rig.store.forget(ALICE)
            assertFalse(switch)
            // Delete Smart Inbox Data keeps it: the account stays signed in and its server setting stays on.
            switch = true
            rig.store.forgetCurrentAccount()
            assertTrue(switch)
        }

    // A-04: "Delete Smart Inbox Data" clears this device's copy after the server's (iOS `forgetCurrentAccount`).
    @Test
    fun `forgetting the current account clears the signed in accounts data and nothing for a guest`() =
        runTest {
            val rig = Rig(this)
            rig.outbox.enqueueText("shared text", ALICE, UUID.randomUUID())
            rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            // The server's import and the capture still waiting in the outbox.
            assertEquals(2, rig.store.rows.size)

            rig.store.forgetCurrentAccount()

            assertTrue(rig.outbox.items(ALICE).isEmpty())
            assertTrue(rig.store.rows.isEmpty())
            assertTrue(
                rig.cache
                    .list()
                    .orEmpty()
                    .isEmpty(),
            )
            // As a guest there is nothing of an account to forget.
            rig.outbox.enqueueText("guest text", "guest", UUID.randomUUID())
            rig.phone.account = "guest"
            rig.store.forgetCurrentAccount()
            assertEquals(1, rig.outbox.items("guest").size)
        }

    @Test
    fun `the cursor loop reads every page and keeps the last cursor`() =
        runTest {
            val rig = Rig(this, pageSize = 2)
            repeat(5) { rig.phone.server.addImport("queued") }
            rig.store.refresh()
            val states = rig.phone.server.bodies("inbox_state")
            assertEquals(3, states.size)
            assertTrue(states[0]["p_since"] == null && states[0]["p_limit"]?.jsonPrimitive?.content == "2")
            assertTrue(states[1]["p_since"] != null && states[2]["p_since"] != null)
            assertNotEquals(states[1]["p_since"]?.jsonPrimitive?.content, states[2]["p_since"]?.jsonPrimitive?.content)
            assertEquals(5, rig.store.rows.size)
            // The next refresh starts from the stored cursor and finds nothing new.
            rig.store.refresh()
            assertEquals(
                "5",
                rig.phone.server
                    .bodies("inbox_state")
                    .last()["p_since"]
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals(5, rig.store.rows.size)
        }

    @Test
    fun `rows that repeat are upserted by id`() =
        runTest {
            val rig = Rig(this)
            val importId = rig.phone.server.addImport("queued")
            rig.store.refresh()
            assertEquals(listOf<String?>("queued"), rig.store.rows.map { it.serverStatus })
            // The worker moves it on; the next poll repeats the row with its new status.
            rig.phone.server.imports.getValue(importId).let {
                it.status = "needs_review"
                it.seq += 100
            }
            rig.store.refresh()
            assertTrue(
                rig.store.rows.size == 1 &&
                    rig.store.rows
                        .first()
                        .status == InboxStatus.NEEDS_REVIEW,
            )
        }

    @Test
    fun `the unresolved count is the servers and includes consent held`() =
        runTest {
            val rig = Rig(this)
            for (status in listOf(
                "needs_review",
                "failed",
                "quota_held",
                "consent_held",
                "ready",
                "filed",
            )) {
                rig.phone.server.addImport(status)
            }
            rig.store.refresh()
            assertEquals(4, rig.store.unresolvedCount)
            val consent = rig.store.rows.first { it.serverStatus == "consent_held" }
            assertTrue(consent.status == InboxStatus.CONSENT_HELD && consent.isUnresolved)
            val ready = rig.store.rows.first { it.serverStatus == "ready" }
            assertTrue(ready.status == InboxStatus.PROCESSING && !ready.isUnresolved)
        }

    @Test
    fun `outbox items take their imports status and a failed item counts`() =
        runTest {
            val rig = Rig(this)
            val sent = rig.outbox.enqueueText("Hotel booking", ALICE, UUID.randomUUID())
            val importId = rig.phone.server.addImport("needs_review", sent.id)
            rig.outbox.move(sent.id, ALICE, InboxStatus.RECEIVED, importId = importId)
            val stuck = rig.outbox.enqueueText("Another", ALICE, UUID.randomUUID())
            rig.outbox.move(stuck.id, ALICE, InboxStatus.FAILED, error = "too_large")
            val waiting = rig.outbox.enqueueText("Third", ALICE, UUID.randomUUID())

            rig.store.refresh()
            assertEquals(InboxStatus.NEEDS_REVIEW, rig.outbox.item(sent.id, ALICE)?.status)
            // The server counts its one unresolved import; the item that never reached it adds one.
            assertEquals(2, rig.store.unresolvedCount)
            val local = rig.store.rows.filter { it.isLocalOnly }
            assertEquals(setOf(stuck.id.toString(), waiting.id.toString()), local.map { it.id }.toSet())
            assertEquals(
                sent.id.toString(),
                rig.store.rows
                    .first { it.importId == importId.toString() }
                    .outboxItemId,
            )

            rig.phone.server.imports.getValue(importId).let {
                it.status = "filed"
                it.seq += 100
            }
            rig.store.refresh()
            assertEquals(InboxStatus.FILED, rig.outbox.item(sent.id, ALICE)?.status)
            rig.phone.server.imports.getValue(importId).let {
                it.status = "dismissed"
                it.seq += 100
            }
            rig.store.refresh()
            assertNull(rig.outbox.item(sent.id, ALICE))
        }

    @Test
    fun `a stale version refetches instead of retrying`() =
        runTest {
            val rig = Rig(this)
            val id = rig.phone.server.addAction("list.add_link", link(), state = "proposed")
            rig.store.refresh()
            val held =
                rig.store.rows
                    .first()
                    .actions
                    .first()
            assertTrue(held.version == 1 && held.state == "proposed")
            // Another device confirmed it first.
            rig.phone.server.setState(id, "dismissed")
            val polls = rig.phone.server.count("inbox_state")
            val outcome = rig.store.decide(held, InboxDecision.Confirm)
            assertEquals(InboxDecisionOutcome.Stale, outcome)
            // Not retried.
            assertEquals(1, rig.phone.server.count("inbox_decide"))
            // Refetched.
            assertTrue(rig.phone.server.count("inbox_state") > polls)
            assertEquals(
                "dismissed",
                rig.store.rows
                    .first()
                    .actions
                    .first()
                    .state,
            )
            assertEquals(
                2,
                rig.store.rows
                    .first()
                    .actions
                    .first()
                    .version,
            )
        }

    // MARK: A capture with nothing to decide (iOS InboxStoreTests)

    @Test
    fun `every capture that waits with nothing to decide can be dismissed`() =
        runTest {
            for (status in listOf("needs_review", "failed", "quota_held", "consent_held")) {
                val rig = Rig(this)
                val sent = rig.outbox.enqueueText("A page title", ALICE, UUID.randomUUID())
                val importId = rig.phone.server.addImport(status, sent.id)
                rig.store.refresh()
                val row = rig.store.rows.first { it.importId == importId.toString() }
                assertTrue(status, row.canDismiss && rig.store.unresolvedCount == 1)
                assertEquals(status, InboxDecisionOutcome.Dismissed, rig.store.dismiss(row))
                val body =
                    rig.phone.server
                        .bodies("inbox_dismiss_import")
                        .first()
                assertEquals(importId.toString(), body["p_import"]?.jsonPrimitive?.content)
                assertTrue(status, rig.store.rows.all { it.serverStatus == "dismissed" && !it.canDismiss })
                assertEquals(status, 0, rig.store.unresolvedCount)
                // The copy this device kept for sending goes with it.
                assertNull(status, rig.outbox.item(sent.id, ALICE))
            }
        }

    @Test
    fun `a capture the server only described can be dismissed`() =
        runTest {
            val rig = Rig(this)
            val importId = rig.phone.server.addImport("needs_review")
            rig.phone.server.imports
                .getValue(importId)
                .understanding =
                buildJsonObject { putJsonArray("subjects") { add(buildJsonObject { put("missing", JsonArray(emptyList())) }) } }
            rig.store.refresh()
            val row = rig.store.rows.first()
            assertTrue(row.canDismiss)
            assertEquals(InboxDecisionOutcome.Dismissed, rig.store.dismiss(row))
            assertEquals(0, rig.store.unresolvedCount)
        }

    @Test
    fun `a server that cannot dismiss it yet says so and keeps the row`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.dismissesNeedsReview = false
            rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            val outcome = rig.store.dismiss(rig.store.rows.first())
            val error = (outcome as InboxDecisionOutcome.Failed).error as InboxApiError.Refused
            assertEquals(InboxApiError.Hint.INVALID_STATE, error.hint)
            assertEquals(listOf(true), rig.store.rows.map { it.canDismiss })
            assertEquals(1, rig.store.unresolvedCount)
            // Not retried.
            assertEquals(1, rig.phone.server.count("inbox_dismiss_import"))
        }

    @Test
    fun `a capture that moved meanwhile is fetched again`() =
        runTest {
            val rig = Rig(this)
            val importId = rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            val row = rig.store.rows.first()
            // Read again on the server: now there is something to decide.
            rig.phone.server.addAction("list.add_link", link(), state = "proposed", importId = importId)
            assertEquals(InboxDecisionOutcome.Stale, rig.store.dismiss(row))
            val now = rig.store.rows.first()
            assertTrue(now.hasProposal && !now.canDismiss)
        }

    @Test
    fun `a capture the server no longer has leaves`() =
        runTest {
            val rig = Rig(this)
            val importId = rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            val row = rig.store.rows.first()
            rig.phone.server.imports
                .remove(importId)
            assertEquals(InboxDecisionOutcome.Dismissed, rig.store.dismiss(row))
            assertTrue(rig.store.rows.isEmpty() && rig.store.unresolvedCount == 0)
        }

    @Test
    fun `offline nothing is dismissed and the row stays`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            rig.phone.server.offline = true
            assertEquals(InboxDecisionOutcome.Failed(InboxApiError.Offline), rig.store.dismiss(rig.store.rows.first()))
            assertEquals(listOf(true), rig.store.rows.map { it.canDismiss })
        }

    @Test
    fun `a capture that never reached the server is removed here even offline`() =
        runTest {
            val rig = Rig(this)
            val stuck = rig.outbox.enqueueText("Too long", ALICE, UUID.randomUUID())
            rig.outbox.move(stuck.id, ALICE, InboxStatus.FAILED, "too_large")
            rig.store.refresh()
            val row = rig.store.rows.first()
            assertTrue(row.isLocalOnly && row.canDismiss)
            rig.phone.server.offline = true
            assertEquals(InboxDecisionOutcome.Dismissed, rig.store.dismiss(row))
            assertTrue(rig.store.rows.isEmpty() && rig.store.unresolvedCount == 0)
            assertTrue(rig.outbox.items(ALICE).isEmpty())
        }

    @Test
    fun `confirming applies at once and undo compensates`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addAction("list.add_link", link(), state = "proposed")
            rig.store.refresh()
            val proposal =
                rig.store.rows
                    .first()
                    .actions
                    .first()
            assertTrue(
                rig.store.rows
                    .first()
                    .hasProposal &&
                    rig.store.unresolvedCount == 1,
            )

            assertTrue("decide failed", rig.store.decide(proposal, InboxDecision.Confirm) is InboxDecisionOutcome.Done)
            assertEquals(1, rig.phone.allItems().size)
            assertEquals(
                "applied",
                rig.store.rows
                    .first()
                    .actions
                    .first()
                    .state,
            )
            assertEquals(0, rig.store.unresolvedCount)

            val applied =
                rig.store.rows
                    .first()
                    .actions
                    .first()
            assertTrue("undo failed", rig.store.undo(applied) is InboxDecisionOutcome.Done)
            assertTrue(rig.phone.allItems().isEmpty())
            assertEquals(
                "undone",
                rig.store.rows
                    .first()
                    .actions
                    .first()
                    .state,
            )
            assertNull(rig.store.keptByUndo[applied.id])
        }

    @Test
    fun `an undo reports what it kept`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addAction("list.add_link", link())
            rig.store.refresh()
            val item = rig.phone.allItems().single()
            val list = rig.phone.allLists().first { it.name == "Saved Links" }
            rig.phone.repository.editItem(list, item.id) { it.copy(name = "My own title") }
            val applied =
                rig.store.rows
                    .first()
                    .actions
                    .first()
            rig.store.undo(applied)
            assertEquals(1, rig.phone.allItems().size)
            assertEquals(listOf(item.id), rig.store.keptByUndo[applied.id])
        }

    @Test
    fun `approved actions are applied on refresh`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addAction("list.add_link", link())
            rig.store.refresh()
            assertEquals(1, rig.phone.allItems().size)
            assertTrue(rig.phone.server.count("inbox_claim_apply") == 1 && rig.phone.server.count("inbox_ack_applied") == 1)
            // Polling again does not apply it again.
            rig.store.refresh()
            assertTrue(rig.phone.allItems().size == 1 && rig.phone.server.count("inbox_claim_apply") == 1)
        }

    @Test
    fun `a reply that arrives after an account change is dropped`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addAction("list.add_link", link())
            val phone = rig.phone
            phone.server.onCall = { name -> if (name == "inbox_state") phone.account = BOB }
            rig.store.refresh()
            phone.server.onCall = null
            assertTrue(rig.store.rows.isEmpty())
            assertTrue(rig.phone.allItems().isEmpty())
            assertEquals(0, rig.phone.server.count("inbox_claim_apply"))
        }

    @Test
    fun `signing out drops the cache and shows nothing`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            assertEquals(1, rig.store.rows.size)
            rig.phone.account = "guest"
            rig.store.refresh()
            assertTrue(rig.store.rows.isEmpty() && rig.store.unresolvedCount == 0)
        }

    @Test
    fun `a relaunch resumes from the cached cursor and rows`() =
        runTest {
            val rig = Rig(this)
            rig.phone.server.addImport("needs_review")
            rig.store.refresh()
            val phone = rig.phone
            val again = InboxStore(phone.api, { phone.account }, phone.applier, { rig.outbox }, rig.cache, phone.prefs)
            phone.server.onCall = {}
            again.refresh()
            assertEquals(
                "1",
                phone.server
                    .bodies("inbox_state")
                    .last()["p_since"]
                    ?.jsonPrimitive
                    ?.content,
            )
            assertTrue(again.rows.size == 1 && again.unresolvedCount == 1)
            assertFalse(again.state.value.isRefreshing)
        }

    // iOS `foregroundIfEnabled` (0f35c01ca): the app coming to the front reads the state and sends the outbox, but only once smart
    // filing is on; off, the outbox is still sent and nothing else touches the network.
    @Test
    fun `coming to the foreground reads and sends only once smart filing is on`() =
        runTest {
            val sent = mutableListOf<String>()
            val rig = Rig(this, sent = sent)
            rig.phone.server.addImport("needs_review")

            rig.store.foreground(smartFilingOn = false)
            assertEquals(0, rig.phone.server.count("inbox_state"))
            assertEquals(listOf(rig.phone.account), sent)

            rig.store.foreground(smartFilingOn = true)
            assertEquals(1, rig.phone.server.count("inbox_state"))
            assertEquals(listOf(rig.phone.account, rig.phone.account), sent)
            assertEquals(1, rig.store.rows.size)
        }
}

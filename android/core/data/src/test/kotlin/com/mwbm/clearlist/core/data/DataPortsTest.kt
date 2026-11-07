package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedItemFields
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exact ports of iOS tests whose rules live in `:core:data` (SYNC_SPEC §9.5, §9.6, §9.8). */
@OptIn(ExperimentalCoroutinesApi::class)
class DataPortsTest {
    /** iOS CollaborationExtrasTests.remoteRowsCarryDueDatesEventsAndMutes. */
    @Test
    fun `remote rows carry due dates events and mutes`() {
        val item =
            SyncJson.decodeFromString<RemoteListItem>(
                """{"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Cake","quantity":1,"unit":"each",
                "category":"bakery","sort_order":0,"is_checked":false,"updated_at":"2026-10-17T09:00:00Z","due_at":"2026-10-25T18:00:00+00:00"}""",
            )
        assertEquals(1_792_951_200L, SyncedItemFields.from(item, ListItem(name = "Cake")).dueAt)
        val list =
            SyncJson.decodeFromString<RemoteList>(
                """{"id":"${UUID.randomUUID()}","user_id":"${UUID.randomUUID()}","name":"Party","emoji":"🎉","list_type":"grocery",
                "accent_color_hex":"#FF2D55","updated_at":"2026-10-17T09:00:00Z","event_at":"2026-10-25T19:00:00Z","event_place":"Hall"}""",
            )
        assertEquals("Hall", SyncedListMetadata.from(list).eventPlace)
        assertEquals(1_792_954_800L, SyncedListMetadata.from(list).eventAt)
        val member =
            SyncJson.decodeFromString<ListShareMember>(
                """{"id":"m","list_id":"l","user_id":"u","role":"editor","display_name":"Sam","alerts_muted":true}""",
            )
        assertEquals(true, member.alertsMuted)
        val older =
            SyncJson.decodeFromString<ListShareMember>(
                """{"id":"m","list_id":"l","user_id":"u","role":"editor","display_name":"Sam"}""",
            )
        assertNull(older.alertsMuted)
    }

    /** iOS FeatureAttributionTests.onlyASignedInUserWithoutANameIsAskedAndOnlyOnce. */
    @Test
    fun `only a signed in user without a name is asked and only once`() {
        assertTrue(DisplayNamePrompt.isNeeded(signedIn = true, displayName = null, alreadyAsked = false))
        assertTrue(DisplayNamePrompt.isNeeded(signedIn = true, displayName = " \n", alreadyAsked = false))
        assertFalse(DisplayNamePrompt.isNeeded(signedIn = true, displayName = "Xavier", alreadyAsked = false))
        assertFalse(DisplayNamePrompt.isNeeded(signedIn = false, displayName = null, alreadyAsked = false))
        assertFalse(DisplayNamePrompt.isNeeded(signedIn = true, displayName = null, alreadyAsked = true))
        val prefs = InMemoryPreferenceStore()
        assertFalse(DisplayNamePrompt.wasAsked(prefs, "USER-A"))
        DisplayNamePrompt.markAsked(prefs, "USER-A")
        assertTrue(DisplayNamePrompt.wasAsked(prefs, "user-a"))
        // Under the prefix account deletion sweeps.
        assertEquals(setOf("clearlist.sharedSync.user-a.displayNamePrompted"), prefs.keys("clearlist.sharedSync.user-a."))
    }

    /** iOS FeatureAttributionTests.personalBackupsNeverStampAndRowsKeepOneShape. */
    @Test
    fun `personal backups never stamp and rows keep one shape`() {
        val list = ClearList(name = "Personal")
        val plain = ListItem(name = "Tea")
        val named = ListItem(name = "Coffee", addedBy = "Sam")
        val snapshot = PersonalBackup.Snapshot.of(list, listOf(plain, named), "user-1")
        val rows = snapshot.items.associateBy { (it["id"] as JsonPrimitive).content }
        assertEquals(JsonNull, rows.getValue(plain.id.toString())["added_by"])
        assertEquals(JsonPrimitive("Sam"), rows.getValue(named.id.toString())["added_by"])
        // A bulk upsert needs identical keys in every row.
        assertEquals(
            1,
            snapshot.items
                .map { it.keys }
                .toSet()
                .size,
        )
    }

    /** iOS SyncMergeAndMoneyTests.requestResumptionRejectsARepurposedPersonalCopyButAllowsLiveEdits (and …RejectsADeletedRetainedList). */
    @Test
    fun `request resumption rejects a repurposed personal copy but allows live edits`() =
        runTest {
            val store = InMemoryStore()
            val backend = FakeBackend()
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val shared = ClearList(name = "Shared", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.OWNER)
            store.put(shared)
            val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
            backend.offline = true
            engine.configure()
            runCurrent()
            backend.offline = false
            // A rename while the request is away is fine.
            store.put(shared.copy(name = "Renamed"))
            engine.createInvite(shared.id, InviteRole.EDITOR)
            // Unshared and re-keyed meanwhile: the old id must not be acted on.
            engine.stopSharing(shared.id)
            assertFailsWith<CancellationException> { engine.createInvite(shared.id, InviteRole.EDITOR) }
            // Deleted meanwhile: likewise.
            val other = shared.copy(id = UUID.randomUUID())
            store.put(other)
            store.deleteList(other.id, "user-a")
            assertFailsWith<CancellationException> { engine.leaveList(other.id) }
        }
}

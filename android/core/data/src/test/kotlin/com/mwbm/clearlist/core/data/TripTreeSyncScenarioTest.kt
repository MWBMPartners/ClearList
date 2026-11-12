package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.sync.ListMetadataJournal
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The sync engine's tree glue, scenario by scenario (holiday plan M5, docs/plans/designs/M5-trips.md §4; the M5 sync
 * review's findings 1-7): what a tree pull may conclude from absence, how the pull is fetched, what sharing a trip does to
 * rows under its root, stops that arrive under a shared root after the share, uploads that would land on a tombstone or
 * pull a moved-out stop back in, pulls older than an upload, how new stops reach members, and the glue the engine runs.
 * No network and no configured engine. Ports of iOS `TripTreeSyncScenarioTests`
 * (ClearlistTests/TripTreeSyncScenarioTests.swift), under the same names. iOS's "iCloud" is another of the owner's devices;
 * Android has none, but answers the same rows the same way.
 */
private const val OWNER_ID = "11111111-1111-1111-1111-111111111111"

class TripTreeSyncScenarioTest {
    private fun lower(id: UUID) = id.toString()

    /** A list made on another of the owner's devices while the trip was still personal there. */
    private fun personalStop(
        name: String,
        under: ClearList,
    ): ClearList =
        stopList(name, under).copy(
            isSharedRemotely = false,
            sharedAccountScope = null,
            shareRole = null,
            shareOwnerId = null,
            backupAccountScope = "acct",
        )

    // Finding 1: absence on the owner's devices

    /** iOS `aSubStopWaitsForAParentICloudHasntDelivered` (TripTreeSyncScenarioTests.swift:82-112). */
    @Test
    fun `a sub-stop waits for a parent iCloud hasn't delivered`() {
        // A added stop S and sub-stop T offline; T reached B before S.
        val root = tripList(shared = true)
        val s = stopList("S", root)
        val t = stopList("T", s)
        val journal = ListMetadataJournal()
        journal.seedMissingBaseline(SyncedListMetadata.from(t), t.id)

        // B's pull must neither delete T, nor upload it (the server would refuse a parent it doesn't have), nor detach it.
        assertTrue(TripTreeSync.plan(root.id, emptyList(), listOf(root, t), journal::hasServerBaseline, isOwner = true).isEmpty)

        // S arrives: both go up, parents first.
        val arrived = TripTreeSync.plan(root.id, emptyList(), listOf(root, s, t), journal::hasServerBaseline, isOwner = true)
        assertEquals(listOf(s.id, t.id), arrived.upload)
        assertTrue(arrived.remove.isEmpty() && arrived.detach.isEmpty())

        // Only the parent's tombstone removes it.
        val deleted =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(s.id, root.id, root.id, deleted = true)),
                listOf(root, t),
                journal::hasServerBaseline,
                isOwner = true,
            )
        assertEquals(listOf(t.id), deleted.remove)
        assertTrue(deleted.upload.isEmpty())

        // A member's copy whose parent is gone everywhere can't stay.
        val memberRoot = tripList(shared = true, role = ShareRole.EDITOR)
        val memberSub = stopList("T", stopList("S", memberRoot))
        assertEquals(
            listOf(memberSub.id),
            TripTreeSync
                .plan(memberRoot.id, emptyList(), listOf(memberRoot, memberSub), {
                    true
                }, isOwner = false)
                .remove,
        )
    }

    // Finding 2: the pull's fetch

    /** iOS `aTruncatedPullDecidesNothingByAbsence` (TripTreeSyncScenarioTests.swift:116-142). */
    @Test
    fun `a truncated pull decides nothing by absence`() {
        val root = UUID.fromString("C0000000-0000-0000-0000-000000000000")
        val a = UUID.fromString("A0000000-0000-0000-0000-000000000000")
        val b = UUID.fromString("B0000000-0000-0000-0000-000000000000")
        // Live rows, plus tombstones only for the lists this device has (deleted stops pile up without bound).
        assertEquals(
            "/rest/v1/grocery_lists?root_list_id=eq.c0000000-0000-0000-0000-000000000000" +
                "&or=(deleted_at.is.null,id.in.(a0000000-0000-0000-0000-000000000000,b0000000-0000-0000-0000-000000000000))" +
                "&select=*&order=id.asc&limit=100",
            TripTreeSync.treePath(root, listOf(b, root, a, b)),
        )
        assertEquals(
            "/rest/v1/grocery_lists?root_list_id=eq.c0000000-0000-0000-0000-000000000000&deleted_at=is.null" +
                "&select=*&order=id.asc&limit=100",
            TripTreeSync.treePath(root, listOf(root)),
        )

        // A full page may have cut rows off: it creates and updates, but absence proves nothing.
        assertTrue(TripTreeSync.isCompletePull(TripTreeSync.TREE_PAGE_LIMIT - 1))
        assertFalse(TripTreeSync.isCompletePull(TripTreeSync.TREE_PAGE_LIMIT))
        val trip = tripList(shared = true)
        val confirmed = stopList("Confirmed", trip)
        val seeded = stopList("Seeded", trip)
        val page = (0 until TripTreeSync.TREE_PAGE_LIMIT).map { treeRow(UUID.randomUUID(), trip.id, trip.id, deleted = true) }
        val complete = TripTreeSync.isCompletePull(page.size)
        assertTrue(
            TripTreeSync
                .plan(trip.id, page, listOf(trip, confirmed, seeded), {
                    it == confirmed.id
                }, isOwner = true, complete = complete)
                .isEmpty,
        )
        assertTrue(
            TripTreeSync.plan(trip.id, page, listOf(trip, confirmed, seeded), { true }, isOwner = false, complete = complete).isEmpty,
        )
    }

    // Finding 3: sharing a trip, stops that arrive later, tombstoned rows

    /** iOS `sharingATripKeepsListsThatLiveOnThisDevice` (TripTreeSyncScenarioTests.swift:146-163). */
    @Test
    fun `sharing a trip keeps lists that live on this device`() {
        val root = tripList() // being shared now
        val kept = stopList("Kept", root)
        val movedOut = ClearList(name = "Moved out", backupAccountScope = "acct") // backed up as a stop, moved out since
        val other = tripList("Spain", shared = true)
        val movedIn = stopList("Seville", other) // moved into another shared trip, its upload pending
        val deletedId = UUID.randomUUID() // deleted while the trip was personal
        val rows =
            listOf(
                treeRow(kept.id, root.id, root.id),
                treeRow(movedOut.id, root.id, root.id),
                treeRow(movedIn.id, root.id, root.id),
                treeRow(deletedId, root.id, root.id),
                treeRow(UUID.randomUUID(), root.id, root.id, deleted = true),
            )
        val index = TripTree.index(listOf(root, kept, movedOut, other, movedIn))
        val actions = TripTreeSync.shareCleanup(rows, setOf(lower(root.id), lower(kept.id))) { index[it] }
        // A list on this device keeps its own shape and is never tombstoned; only a list no device has is.
        assertEquals(
            listOf(ShareCleanup.Reshape(movedOut.id), ShareCleanup.Upload(movedIn.id, other.id), ShareCleanup.Tombstone(lower(deletedId))),
            actions,
        )
    }

    /** iOS `aStopICloudBringsAfterTheShareIsAdoptedWithNewIDs` (TripTreeSyncScenarioTests.swift:165-203). */
    @Test
    fun `a stop iCloud brings after the share is adopted with new IDs`() {
        // B made Naples (and Vomero under it) while the trip was personal; A shared the trip before they arrived, so A's share
        // tombstoned their backed-up rows. Now they reach A: personal lists under a shared root.
        val root = tripList(shared = true)
        val late = personalStop("Naples", root)
        val sub = personalStop("Vomero", late)
        val fresh = personalStop("Capri", root) // made after the share: never uploaded
        val plain = ClearList(name = "Groceries", backupAccountScope = "acct")
        val planId = UUID.randomUUID()
        val candidates = TripTreeSync.readoptCandidates(root.id, listOf(root, late, sub, fresh, plain), "acct")
        assertEquals(setOf(late.id, sub.id, fresh.id), candidates.map { it.id }.toSet())

        val result = TripTreeSync.readopt(candidates, setOf(late.id, sub.id), root) { if (it == late.id) listOf(planId) else emptyList() }
        val byOld = result.lists.toMap()
        val newLate = byOld.getValue(late.id)
        val newSub = byOld.getValue(sub.id)
        val newFresh = byOld.getValue(fresh.id)
        // A tombstoned id can't be revived (merge-duplicates keeps `deleted_at`): new ids, the same on every device, so two
        // owner devices adopting it never make two stops.
        assertEquals(TripTreeSync.readoptedId(late.id), newLate.id)
        assertEquals(TripTreeSync.readoptedId(sub.id), newSub.id)
        assertEquals(TripTreeSync.readoptedId(planId), result.ids[planId])
        assertEquals(newLate.id, result.ids[late.id])
        assertNotEquals(late.id, newLate.id)
        assertEquals(TripTreeSync.readoptedId(late.id), TripTreeSync.readoptedId(late.id))
        // The derivation iOS repeats: SHA-256 of "clearlist.readopt.<lowercase id>", version 5 and variant bits.
        assertEquals(
            UUID.fromString("1313c844-ff44-577d-939b-cb24c2ee96ac"),
            TripTreeSync.readoptedId(UUID.fromString("A0000000-0000-0000-0000-000000000000")),
        )
        assertEquals(fresh.id, newFresh.id)
        assertEquals(newLate.id, newSub.parentListId)
        assertEquals(root.id, newSub.rootListId)
        assertEquals(root.id, newLate.parentListId)
        for (list in listOf(newLate, newSub, newFresh)) {
            assertTrue(list.isSharedRemotely && list.shareRole == ShareRole.OWNER && list.sharedAccountScope == "acct" && list.isArchived)
        }
        // The tree pull then uploads them, parents first.
        val pull =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(late.id, root.id, root.id, deleted = true), treeRow(sub.id, late.id, root.id, deleted = true)),
                listOf(root, newLate, newSub, newFresh),
                { false },
                isOwner = true,
            )
        assertEquals(setOf(newLate.id, newSub.id, newFresh.id), pull.upload.toSet())
        assertEquals(newSub.id, pull.upload.last())
        assertTrue(pull.remove.isEmpty())
    }

    /** iOS `uploadsNeverLandOnATombstone` (TripTreeSyncScenarioTests.swift:205-220). */
    @Test
    fun `uploads never land on a tombstone`() {
        val root = UUID.randomUUID()
        val other = UUID.randomUUID()
        val id = UUID.randomUUID()
        assertEquals(TreeUploadCheck.UPLOAD, TripTreeSync.uploadCheck(null, root, intended = false))
        // Deleted in this tree: deletion wins, even over this device's own add.
        val here = treeRow(id, root, root, deleted = true)
        assertEquals(TreeUploadCheck.REMOVE, TripTreeSync.uploadCheck(here, root, intended = false))
        assertEquals(TreeUploadCheck.REMOVE, TripTreeSync.uploadCheck(here, root, intended = true))
        // Deleted elsewhere: this device's move goes up under new ids; another device's copy waits for the device that moved it.
        val elsewhere = treeRow(id, other, other, deleted = true)
        assertEquals(TreeUploadCheck.REIDENTIFY, TripTreeSync.uploadCheck(elsewhere, root, intended = true))
        assertEquals(TreeUploadCheck.WAIT, TripTreeSync.uploadCheck(elsewhere, root, intended = false))
        // An upsert that "succeeded" on a deleted row comes back with `deleted_at`: read the same way, not accepted.
        assertEquals(TreeUploadCheck.REMOVE, TripTreeSync.uploadCheck(treeRow(id, root, root, deleted = true), root, intended = true))
    }

    // Finding 4: a pull older than the device's newer knowledge

    /** iOS `aPullOlderThanAnUploadDoesntDetachIt` (TripTreeSyncScenarioTests.swift:224-249). */
    @Test
    fun `a pull older than an upload doesn't detach it`() {
        val root = tripList(shared = true)
        val added = stopList("Added during the pull", root)
        // The upload's reply confirmed it after the pull's fetch began; the older snapshot lacks it.
        assertTrue(
            TripTreeSync
                .plan(root.id, emptyList(), listOf(root, added), {
                    true
                }, isOwner = true, changedDuringPull = setOf(added.id))
                .isEmpty,
        )
        // A member's copy that a realtime insert created during the pull.
        val memberRoot = tripList(shared = true, role = ShareRole.EDITOR)
        val adopted = stopList("Adopted during the pull", memberRoot)
        assertTrue(
            TripTreeSync
                .plan(memberRoot.id, emptyList(), listOf(memberRoot, adopted), {
                    true
                }, isOwner = false, changedDuringPull = setOf(adopted.id))
                .isEmpty,
        )
        // A stop removed during the pull isn't re-created from the older snapshot, nor is a fresher copy overwritten.
        val removedId = UUID.randomUUID()
        val stale =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(removedId, root.id, root.id), treeRow(added.id, root.id, root.id, name = "Older name")),
                listOf(root, added),
                { true },
                isOwner = true,
                changedDuringPull = setOf(removedId, added.id),
            )
        assertTrue(stale.isEmpty)
        // A tombstone is final: it still removes.
        val tombstone =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(added.id, root.id, root.id, deleted = true)),
                listOf(root, added),
                { true },
                isOwner = true,
                changedDuringPull = setOf(added.id),
            )
        assertEquals(listOf(added.id), tombstone.remove)
    }

    // Finding 5: new stops reach members with their plans

    /** iOS `newStopsReachMembersWithTheirPlans` (TripTreeSyncScenarioTests.swift:253-285). */
    @Test
    fun `new stops reach members with their plans`() {
        val rootId = UUID.fromString("C0000000-0000-0000-0000-000000000000")
        val root = "c0000000-0000-0000-0000-000000000000"
        // A trip without stops already listens for its first stop's row.
        assertEquals(
            listOf(
                RealtimePostgresBinding("*", "list_items", "list_id=in.($root)"),
                RealtimePostgresBinding("*", "grocery_lists", "id=eq.$root"),
                RealtimePostgresBinding("*", "grocery_lists", "root_list_id=eq.$root"),
                RealtimePostgresBinding("INSERT", "list_activity", "list_id=in.($root)"),
                RealtimePostgresBinding("*", "list_shares", "list_id=eq.$root"),
            ),
            TripTreeSync.bindings(rootId, listOf(rootId), isTree = true),
        )
        // A plain list keeps today's four. When a channel joins again, and what it owes then, is the engine's
        // (`TripTreeEngineTest` › a trip's channel rejoins and catches up only when its bindings change).
        val plain = TripTreeSync.bindings(rootId, listOf(rootId), isTree = false)
        assertEquals(4, plain.size)
        assertEquals("list_id=eq.$root", plain[0].filter)

        // A realtime row that creates a stop pulls its items at once: its plans' events were filtered out until the rebind.
        val trip = tripList(shared = true, role = ShareRole.EDITOR)
        val newId = UUID.randomUUID()
        val created =
            TripTreeSync.plan(trip.id, listOf(treeRow(newId, trip.id, trip.id)), listOf(trip), {
                true
            }, isOwner = false, complete = false)
        assertEquals(listOf(newId), TripTreeSync.itemPulls(created, complete = false))
        // A tree pull pulls every list's items itself.
        assertTrue(TripTreeSync.itemPulls(created, complete = true).isEmpty())

        // After a rebind, once the new join is acknowledged, the tree is pulled (events on any list during the switch are
        // only in a pull), once.
        val catchUps = TreeCatchUps()
        catchUps.rebound(rootId)
        val another = catchUps.joined(UUID.randomUUID())
        val first = catchUps.joined(rootId)
        val second = catchUps.joined(rootId)
        assertTrue(!another && first && !second)
    }

    // Finding 6: members' zombie stops

    /** iOS `membersDropStopsTheServerNoLongerHas` (TripTreeSyncScenarioTests.swift:289-298). */
    @Test
    fun `members drop stops the server no longer has`() {
        // No baseline: mirrored from the member's other device, or wiped by a demotion.
        val root = tripList(shared = true, role = ShareRole.VIEWER)
        val s1 = stopList(under = root)
        val s2 = stopList(under = s1)
        val complete = TripTreeSync.plan(root.id, emptyList(), listOf(root, s1, s2), { false }, isOwner = false)
        assertEquals(listOf(s2.id, s1.id), complete.remove)
        assertTrue(complete.upload.isEmpty() && complete.detach.isEmpty())
        // A single realtime row says nothing about the rest.
        assertTrue(TripTreeSync.plan(root.id, emptyList(), listOf(root, s1, s2), { false }, isOwner = false, complete = false).isEmpty)
    }

    // Finding 7: an upload must not pull a moved-out stop back in

    /** iOS `anUploadNeverPullsAMovedOutStopBackIn` (TripTreeSyncScenarioTests.swift:302-326). */
    @Test
    fun `an upload never pulls a moved-out stop back in`() {
        val root = UUID.randomUUID()
        val other = UUID.randomUUID()
        val id = UUID.randomUUID()
        // A moved it out online; B's copy arrived before A's detach did.
        val movedOut = treeRow(id, null, null)
        assertEquals(TreeUploadCheck.WAIT, TripTreeSync.uploadCheck(movedOut, root, intended = false))
        assertEquals(TreeUploadCheck.WAIT, TripTreeSync.uploadCheck(treeRow(id, other, other), root, intended = false))
        // This device moved a backed-up list in: its row is still the backup's, at the top level. It goes up.
        assertEquals(TreeUploadCheck.UPLOAD, TripTreeSync.uploadCheck(movedOut, root, intended = true))
        // Another device uploaded it after this pull's snapshot: the server's copy wins, nothing is sent.
        val landed = treeRow(id, root, root)
        assertEquals(TreeUploadCheck.ADOPT, TripTreeSync.uploadCheck(landed, root, intended = false))
        assertEquals(TreeUploadCheck.UPLOAD, TripTreeSync.uploadCheck(landed, root, intended = true))

        // In a batch, a list waits (or goes) with its parent; a new child of an uploadable parent goes.
        val trip = tripList(shared = true)
        val parent = stopList("Rome", trip)
        val child = stopList("Trastevere", parent)
        val next = stopList("Florence", trip)
        val checks =
            TripTreeSync.uploadChecks(
                listOf(parent, child, next),
                listOf(treeRow(parent.id, null, null), treeRow(next.id, trip.id, trip.id, deleted = true)),
                trip.id,
            ) { false }
        assertEquals(listOf(parent.id, child.id, next.id), checks.map { it.first })
        assertEquals(listOf(TreeUploadCheck.WAIT, TreeUploadCheck.WAIT, TreeUploadCheck.REMOVE), checks.map { it.second })
        val fresh = TripTreeSync.uploadChecks(listOf(parent, child), emptyList(), trip.id) { false }
        assertEquals(listOf(TreeUploadCheck.UPLOAD, TreeUploadCheck.UPLOAD), fresh.map { it.second })
    }

    // The engine's glue (finding 13)

    /** iOS `adoptedStopsTakeTheServersCopyAndTheTripsSharing` (TripTreeSyncScenarioTests.swift:330-353). */
    @Test
    fun `adopted stops take the server's copy and the trip's sharing`() {
        val root = tripList(shared = true, role = ShareRole.EDITOR)
        val id = UUID.randomUUID()
        val remote = treeRow(id, root.id, root.id, name = "Naples", extra = mapOf("sort_order_in_parent" to JsonPrimitive(2)))
        var adopted = TripTreeSync.adoptRemote(remote, null, root)!!
        assertEquals(id, adopted.id)
        assertEquals("Naples", adopted.name)
        assertEquals(root.id, adopted.parentListId)
        assertEquals(root.id, adopted.rootListId)
        assertEquals(2, adopted.sortOrderInParent)
        assertTrue(adopted.isArchived)
        assertEquals("In a trip", adopted.archiveReason)
        assertTrue(adopted.isSharedRemotely)
        assertEquals(ShareRole.EDITOR, adopted.shareRole)
        assertEquals("acct", adopted.sharedAccountScope)
        // A revoked copy (a rejoined trip) is reused and takes the server's copy.
        val revoked = stopList("Old", root).copy(shareRole = ShareRole.REVOKED)
        val again = TripTreeSync.adoptRemote(treeRow(revoked.id, root.id, root.id, name = "New"), revoked, root)!!
        assertEquals(revoked.id, again.id)
        assertEquals("New", again.name)
        assertEquals(ShareRole.EDITOR, again.shareRole)
        // Which updates are merged and which adopted anew.
        assertEquals(TreeUpdateAction.MERGE, TripTreeSync.updateAction(adopted, root, isTracked = true))
        assertEquals(TreeUpdateAction.ADOPT, TripTreeSync.updateAction(adopted, root, isTracked = false))
        adopted = adopted.copy(shareRole = ShareRole.REVOKED)
        assertEquals(TreeUpdateAction.ADOPT, TripTreeSync.updateAction(adopted, root, isTracked = true))
    }

    /** iOS `aRefusedBulkUploadIsRetriedRowByRow` (TripTreeSyncScenarioTests.swift:355-377). */
    @Test
    fun `a refused bulk upload is retried row by row`() =
        runTest {
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            val c = UUID.randomUUID()
            val refusal = SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: trips go three levels deep"}""")
            val sent = mutableListOf<List<String>>()
            val uploads = listOf(a, b, c).map { it to JsonObject(mapOf("id" to JsonPrimitive(lower(it)))) }
            val result =
                TripTreeSync.uploadRows(uploads) { rows ->
                    val ids = rows.map { (it["id"] as JsonPrimitive).content }
                    sent += ids
                    if (ids.size > 1 || ids == listOf(lower(b))) throw refusal
                    if (ids == listOf(lower(c))) listOf(treeRow(c, UUID.randomUUID(), UUID.randomUUID(), deleted = true)) else emptyList()
                }
            assertEquals(listOf(listOf(lower(a), lower(b), lower(c)), listOf(lower(a)), listOf(lower(b)), listOf(lower(c))), sent)
            assertEquals(TreeUploadResult(accepted = listOf(a), refused = listOf(b), tombstoned = listOf(c), stopped = false), result)

            // Offline mid-way: the rest waits for the next pull.
            var calls = 0
            val offline =
                TripTreeSync.uploadRows(uploads) {
                    calls++
                    if (calls == 1) throw refusal
                    throw IOException("offline")
                }
            assertTrue(offline.accepted.isEmpty() && offline.refused.isEmpty() && offline.stopped)
            assertEquals(2, calls)
        }

    // Review 2, S2: absence a member's pull may act on

    /** iOS `membersDecideAbsenceOnlyForListsTheFetchAskedAbout` (TripTreeSyncScenarioTests.swift:380-402). */
    @Test
    fun `members decide absence only for lists the fetch asked about`() {
        val root = tripList(shared = true, role = ShareRole.EDITOR)
        val known = stopList("Known", root)
        val brought = stopList("Brought", root) // arrived after the fetch began
        val sub = stopList("Sub", stopList("Not here", root))
        val asked = setOf(root.id, known.id)
        val member = TripTreeSync.plan(root.id, emptyList(), listOf(root, known, brought, sub), { true }, isOwner = false, asked = asked)
        // Only what the fetch asked about is gone; an unasked sub-stop whose parent isn't here waits too.
        assertEquals(listOf(known.id), member.remove)
        assertTrue(member.upload.isEmpty() && member.detach.isEmpty())
        // Asked about, the same lists go (deepest first), as before.
        assertEquals(
            setOf(known.id, brought.id, sub.id),
            TripTreeSync
                .plan(
                    root.id,
                    emptyList(),
                    listOf(root, known, brought, sub),
                    { true },
                    isOwner = false,
                    asked =
                        asked + brought.id + sub.id,
                ).remove
                .toSet(),
        )
        // A tombstone removes whatever the fetch asked.
        val tombstoned =
            TripTreeSync.plan(
                root.id,
                listOf(treeRow(brought.id, root.id, root.id, deleted = true)),
                listOf(root, brought),
                { true },
                isOwner = false,
                asked = setOf(root.id),
            )
        assertEquals(listOf(brought.id), tombstoned.remove)
        // The owner's rules don't depend on it.
        val owner = tripList(shared = true)
        val added = stopList("Added", owner)
        assertEquals(
            listOf(added.id),
            TripTreeSync.plan(owner.id, emptyList(), listOf(owner, added), { false }, isOwner = true, asked = setOf(owner.id)).upload,
        )
    }

    // Review 2, S3: a backup reshapes only a row it shaped itself

    /** iOS `aBackupClearsAShapeOnlyItLastSent` (TripTreeSyncScenarioTests.swift:406-451). */
    @Test
    fun `a backup clears a shape only it last sent`() =
        runTest {
            val root = tripList()
            var rome = stopList("Rome", root)
            val plain = ClearList(name = "Groceries", backupAccountScope = "acct")
            val sent = mutableListOf<List<JsonObject>>()
            val uploader = PersonalBackup.Uploader(lists = { sent += it }, items = {})
            val uploaded = mutableMapOf<String, String>()

            suspend fun backUp() {
                sent.clear()
                val snapshots =
                    PersonalBackup.backedUp(listOf(root, rome, plain), "acct").map {
                        PersonalBackup.Snapshot.of(it, emptyList(), OWNER_ID, uploaded[it.id.toString()])
                    }
                PersonalBackup.upload(snapshots, uploaded, uploader)
            }

            fun row(list: ClearList) = sent.flatten().firstOrNull { (it["id"] as JsonPrimitive).content == lower(list.id) }
            val shape = listOf("layout", "parent_list_id", "root_list_id", "sort_order_in_parent")

            // The stop's shape goes up, and the ledger remembers that it did; a plain list sends none.
            backUp()
            assertEquals(JsonPrimitive(lower(root.id)), row(rome)?.get("parent_list_id"))
            assertTrue(PersonalBackup.Snapshot.hadStructure(uploaded[rome.id.toString()]))
            assertFalse(PersonalBackup.Snapshot.hadStructure(uploaded[plain.id.toString()]))
            assertTrue(shape.none { row(plain)?.containsKey(it) == true })

            // Moved out of the personal trip and turned back into a plain list before the next backup: this device's own last
            // backup sent a shape, so the four nulls follow. (Moved out only, it keeps its layout, whose row carries all four
            // anyway.)
            rome = TripTreeEdits.moveOutOfTrip(rome, listOf(root, rome))!!
            rome = TripTreeEdits.turnBackIntoList(rome, listOf(root, rome))!!
            assertFalse(SyncedListMetadata.from(rome).hasStructure)
            backUp()
            assertTrue(shape.all { row(rome)?.get(it) == JsonNull })
            assertFalse(PersonalBackup.Snapshot.hadStructure(uploaded[rome.id.toString()]))
            // Once they've landed, nothing changed: no upload, and never nulls again.
            backUp()
            assertTrue(sent.isEmpty())
            rome = rome.copy(name = "Roma")
            backUp()
            assertEquals(JsonPrimitive("Roma"), row(rome)?.get("name"))
            assertTrue(shape.none { row(rome)?.containsKey(it) == true })
            // A list the ledger never saw with a shape never sends nulls (a device that hasn't yet received a move into a
            // shared trip must not move the list back out).
            assertTrue(
                shape.none {
                    PersonalBackup.Snapshot
                        .of(plain, emptyList(), OWNER_ID, null)
                        .list
                        .containsKey(it)
                },
            )
            assertTrue(
                shape.none {
                    PersonalBackup.Snapshot
                        .of(plain, emptyList(), OWNER_ID, "abc=")
                        .list
                        .containsKey(it)
                },
            )
        }
}

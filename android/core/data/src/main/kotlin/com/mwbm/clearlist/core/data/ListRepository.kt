package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.inbox.isKeptPrivate
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.CompanionToggle
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ListSchedule
import com.mwbm.clearlist.core.featureslogic.ListTemplates
import com.mwbm.clearlist.core.featureslogic.PermanentListCycle
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.featureslogic.TickOutcome
import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * Every change a screen makes to lists and items. iOS edits the SwiftData models in place and its save observer
 * (with the hot paths) tells the sync engine; Android has no save observer, so each write here tells the engine
 * itself, right after the local write (SYNC_SPEC §2.9):
 *
 * - an item added: [SharedListSyncEngine.itemAdded], sent at once with "added" in the feed. Items a link adds go
 *   through [SharedListSyncEngine.itemEdited] instead: sent after the 400 ms pause, no feed entry, as only iOS's save
 *   observer sends them;
 * - ticked or unticked: [SharedListSyncEngine.itemToggled]; from the shopping notification's rows,
 *   [SharedListSyncEngine.itemEdited], as only iOS's save observer sends a queued toggle;
 * - a chip bumping an item's quantity: [SharedListSyncEngine.pushItem];
 * - an item given to someone, or to nobody: [SharedListSyncEngine.itemAssigned], sent at once with the feed's
 *   `claimed`, `assigned` or `unassigned`; several at once (Share Out, Take Turns, Clear): [SharedListSyncEngine.itemsAssigned];
 * - any other edit of an item, and each item a reorder moves: [SharedListSyncEngine.itemEdited];
 * - an item deleted, and each item Clear Collected removes: [SharedListSyncEngine.itemWillBeDeleted], before the
 *   local delete;
 * - every write of a list: [SharedListSyncEngine.listEdited], as iOS's save observer records every saved list (only
 *   the name, emoji, colour, budget and event reach the server; an unchanged one sends nothing);
 * - a shared list deleted: [SharedListSyncEngine.deleteList] (leave, or stop sharing), never item tombstones.
 *
 * The engine ignores personal lists and any it doesn't sync for its account. What it sends of a shared copy is cut to
 * the server bounds (SYNC_SPEC §7.2), and so is what's stored here: iOS cuts the model it sends (`outgoingFields`,
 * `outgoingMetadata`), so its copy is the server's and every other member's. A personal list is kept whole until the
 * backup takes it ([PersonalBackup], iOS's `Snapshot`). Writes act on the copy a screen read
 * ([ClearList.key]), inside one transaction with the read they depend on. A shared copy that isn't the signed-in
 * account's is left alone (iOS shows only `isVisibleToCurrentAccount` lists), and a view-only copy takes only this
 * device's own flags (pin, archive). Each write and the engine calls reporting it are one step
 * ([SharedListSyncEngine.localEdit]): a server row the engine is applying lands before or after it, never in between, as
 * iOS makes both on the main actor. Use from the main thread, where the engine is confined.
 */
public class ListRepository(
    private val store: ListStore,
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val clock: () -> Instant = Instant::now,
    /** Run before a list is deleted: V2 takes its recipes off it first ([RecipeAdoption]). */
    private val beforeDelete: suspend () -> Unit = {},
    /** A linked item became bought, or stopped being: the row to record or remove it as ([PurchaseHistoryRecorder.record]). */
    private val purchased: suspend (ClearList, ListItem) -> Unit = { _, _ -> },
    /** Another row has taken over from a deleted item: what this phone keeps under its id goes with it. */
    private val handedOver: (old: UUID, new: UUID) -> Unit = { _, _ -> },
    /** The person gave a list another name on this phone (A13: an unlock goes with the name it was given under). */
    private val renamedHere: (ClearList, old: String) -> Unit = { _, _ -> },
) {
    /** Whether [list] is "Kept for later", which is private. */
    public fun isKept(list: ClearList): Boolean = isKeptPrivate(list, auth.accountScope)

    /** Whether this account may add to [list] (the list's rules on a shared one). */
    internal fun mayAdd(list: ClearList): Boolean = engine.canAddTo(list)

    /** [old] is now [new], on another list: the plain rows that showed it show [new], so neither is kept twice. */
    internal suspend fun moveShown(
        old: UUID,
        new: UUID,
    ) {
        val rows = store.placeRows(auth.accountScope).filter { it.second.sameItemId == old }
        for ((list, row) in rows) {
            store.edit(list.key) { _ -> item(row.id)?.let { saveItem(it.copy(sameItemId = new)) } }
        }
        handedOver(old, new)
    }

    /**
     * Call just before [doomed] really go from [from] (ARCHITECTURE A12, UNI-04; iOS `ItemPlaces.handOver`): one that plain
     * rows show hands its details and photo to the first of the person's own rows, so removing it from one list never loses
     * it from the others.
     */
    private suspend fun handOver(
        from: ClearList,
        doomed: List<ListItem>,
    ): Unit = handingOverRows(doomed.map { from to it })()

    /**
     * The same for whole lists that are about to go (a list, or a trip with its stops): read now, while they are here, and
     * run the result once they have gone, so a delete that fails leaves nothing twice.
     */
    public suspend fun handingOver(doomed: List<ClearList>): suspend () -> Unit =
        handingOverRows(doomed.flatMap { list -> store.items(list.key).map { list to it } })

    private suspend fun handingOverRows(doomed: List<Pair<ClearList, ListItem>>): suspend () -> Unit {
        val originals = doomed.filter { it.second.sameItemId == null }
        if (originals.isEmpty()) return {}
        val rows = store.placeRows(auth.accountScope)
        val gone = doomed.map { it.second.id }.toSet()
        val heirs =
            originals.mapNotNull { (from, item) ->
                val others = rows.filter { it.second.sameItemId == item.id && it.second.id !in gone }.sortedBy { it.second.createdAt }
                val heir = others.firstOrNull { !it.first.isSharedRemotely } ?: return@mapNotNull null
                Handover(item, store.observePhoto(from.key, item.id).first(), heir, others - heir)
            }
        return { heirs.forEach { handOver(it) } }
    }

    private class Handover(
        val item: ListItem,
        val photo: ByteArray?,
        val heir: Pair<ClearList, ListItem>,
        val others: List<Pair<ClearList, ListItem>>,
    )

    private suspend fun handOver(handover: Handover) {
        val item = handover.item
        val (list, heir) = handover.heir
        handedOver(item.id, heir.id)
        store.edit(list.key) { _ ->
            val row = item(heir.id) ?: return@edit
            saveItem(
                row.copy(
                    sameItemId = null,
                    quantity = item.quantity,
                    unit = item.unit,
                    category = item.category,
                    notes = item.notes,
                    estimatedPrice = item.estimatedPrice,
                    costMinor = item.costMinor,
                    currency = item.currency,
                    link = item.link,
                    linkPrice = item.linkPrice,
                    dueDate = item.dueDate,
                    factsJson = item.factsJson,
                ),
            )
            handover.photo?.let { savePhoto(row.id, it) }
        }
        for ((other, row) in handover.others) {
            store.edit(other.key) { _ -> item(row.id)?.let { saveItem(it.copy(sameItemId = heir.id)) } }
        }
    }

    /** Personal, or this account's own shared copy. */
    internal fun isMine(list: ClearList): Boolean = list.isVisible(auth.accountScope)

    /** iOS `AccountDataMigration.bindNewPersonalList`: backed up by the signed-in account, else "unassigned". */
    private fun backupScope(): String = if (auth.isAuthenticated) auth.accountScope else ClearList.UNASSIGNED_SCOPE

    /** This account's shared copy that it can edit: what the engine sends of it, it keeps cut to the server bounds. */
    private val ClearList.isSent: Boolean get() = isSharedRemotely && !isSharedViewer

    /** The list as it's stored: cut to the server bounds when it's sent ([isSent]), else as it is. */
    private fun ClearList.asStored(): ClearList = if (isSent) fitServerBounds() else this

    /** An item of [list] as it's stored: cut to the server bounds when the list is sent ([isSent]), else as it is. */
    private fun ListItem.asStored(list: ClearList): ListItem = if (list.isSent) fitServerBounds() else this

    // Lists

    /** A new personal list (New List, a template started, a packing list), with [items] if it starts with some. */
    public suspend fun createList(
        list: ClearList,
        items: List<ListItem> = emptyList(),
    ): ClearList {
        val personal =
            list.copy(
                isSharedRemotely = false,
                sharedAccountScope = null,
                shareRole = null,
                shareOwnerId = null,
                backupAccountScope = backupScope(),
            )
        store.insertList(personal, items)
        engine.listEdited(personal)
        return personal
    }

    /**
     * A new personal list started from [template] (New List's template chips; iOS `ListTemplates.startList`): [make]
     * gets the template and its items as stored now and builds the list and its items, which are then created as
     * [createList] does. Null, with nothing created, when the template has gone (sync deleted it; iOS
     * `dropDeletedTemplate`), isn't this account's, or [make] builds nothing.
     */
    public suspend fun startList(
        template: ClearList,
        make: (template: ClearList, items: List<ListItem>) -> Pair<ClearList, List<ListItem>>?,
    ): ClearList? {
        if (!isMine(template)) return null
        val current = store.list(template.key) ?: return null
        val (list, items) = make(current, store.items(current.key)) ?: return null
        return createList(list, items)
    }

    /** "Rename List": trimmed of spaces and tabs; a blank name changes nothing. Not on a view-only copy. */
    public suspend fun rename(
        list: ClearList,
        name: String,
    ): ClearList? {
        val trimmed = SwiftText.trimmedOfSpaces(name)
        if (trimmed.isEmpty()) return null
        return editList(list) { it.copy(name = trimmed) }
    }

    /**
     * Any other change to a list's details (icon and colour, budget, event, schedule …), applied to the list as
     * stored now. Not on a view-only copy.
     */
    public suspend fun editList(
        list: ClearList,
        change: (ClearList) -> ClearList,
    ): ClearList? = writeList(list, editable = true, change)

    /**
     * The event with its range and structured place (holiday plan M4, design §5): the start, the end, the text and the
     * place, written together so the text names the place (`EventPlace.effective`) and the two sync groups travel whole.
     * Nothing is written when they're what the list has already; a shared copy's are fitted where they're written
     * ([fitServerBounds]: an end that doesn't count, or a place outside the server's checks, is dropped).
     */
    public suspend fun setEvent(
        list: ClearList,
        date: Instant?,
        end: Instant?,
        placeText: String?,
        place: Place?,
    ): ClearList? =
        writeList(list, editable = true) { current ->
            current
                .copy(eventDate = date, eventEndDate = end, eventPlace = placeText, place = place)
                .takeIf { it != current }
        }

    /** Pin or unpin (also on a view-only copy: pinning is this device's). */
    public suspend fun setPinned(
        list: ClearList,
        pinned: Boolean,
    ): ClearList? = writeList(list, editable = false) { it.copy(isPinned = pinned) }

    /** Lock or unlock: a permanent list is never deleted or archived. Not on a view-only copy. */
    public suspend fun setPermanent(
        list: ClearList,
        permanent: Boolean,
    ): ClearList? = writeList(list, editable = true) { it.copy(isPermanent = permanent) }

    /** Archives with an optional reason (iOS `performArchive`). A permanent list stays. */
    public suspend fun archive(
        list: ClearList,
        reason: String?,
    ): ClearList? = writeList(list, editable = false) { if (it.isPermanent) null else it.copy(isArchived = true, archiveReason = reason) }

    /** Back from the archive, an open list again: no "done, archive it?" nudge (iOS `restoreFromArchive`). */
    public suspend fun restoreFromArchive(list: ClearList): ClearList? {
        // An orphaned stop (its trip isn't on this device) is restored as a list of its own (iOS `restore`,
        // ViewsArchivedListsView.swift:206-218; M5 design 3.3): out of its trip first. When that refuses (a member's copy,
        // a stop with stops of its own) it keeps its place in the tree, still filed, and nothing is restored.
        val lists = if (list.parentListId != null) store.observeTree(list.treeRootId, auth.accountScope).first() else emptyList()
        return writeList(list, editable = false) { current ->
            val out =
                if (current.parentListId !=
                    null
                ) {
                    TripTreeEdits.moveOutOfTrip(current, lists, clock()) ?: return@writeList null
                } else {
                    current
                }
            out.copy(isArchived = false, completedAt = null)
        }
    }

    /**
     * "Save Copy as Template" (iOS `ListTemplates.saveAsTemplate`): a new personal template copied from [list] and its
     * items as stored now, every item unticked; the list itself stays as it is. A view-only copy can be saved too, as
     * on iOS: the template is the person's own. Null when the list has gone or isn't this account's.
     */
    public suspend fun saveAsTemplate(list: ClearList): ClearList? {
        if (!isMine(list)) return null
        val current = store.list(list.key) ?: return null
        val (template, items) = ListTemplates.saveAsTemplate(current, store.items(current.key), clock())
        return createList(template, items)
    }

    /**
     * "Move to Templates" (iOS `HomeView.markAsTemplate`): the list itself becomes a template, unpinned, no longer
     * permanent or complete, every ticked item unticked. Never a shared list, whose members would lose it
     * ([ListTemplates.canMoveToTemplates]), so nothing here reaches the server.
     */
    public suspend fun moveToTemplates(list: ClearList): ClearList? {
        if (!isMine(list)) return null
        val now = clock()
        val (written, unticked) =
            store.edit(list.key) { current ->
                if (!ListTemplates.canMoveToTemplates(current)) return@edit null
                val (template, changed) = ListTemplates.movedToTemplates(current, items(), now)
                changed.forEach { saveItem(it) }
                template.copy(updatedAt = now).also { saveList(it) } to changed
            } ?: return null
        unticked.forEach { engine.itemEdited(it, written) }
        engine.listEdited(written)
        return written
    }

    /** "Move to Lists": a template becomes an everyday list again (ViewsHomeView.swift:1377-1384). Not on a view-only copy. */
    public suspend fun moveToLists(template: ClearList): ClearList? =
        writeList(template, editable = true) { if (it.isTemplate) it.copy(isTemplate = false) else null }

    /**
     * Deletes a list (iOS `ListDeletion.delete`; [ListDeleter] calls this when its Undo window ends). A personal
     * list goes at once. A shared one goes through the engine, which leaves it, or stops sharing first, so other
     * members keep their items; if that fails (offline, say) it throws and the list stays. Permanent lists stay.
     */
    public suspend fun deleteList(list: ClearList) {
        if (!isMine(list)) return
        val current = store.list(list.key)?.takeIf { !it.isPermanent } ?: return
        beforeDelete()
        val handOn = handingOver(listOf(current))
        if (current.isSharedRemotely) {
            engine.deleteList(current.id)
        } else {
            store.edit(current.key) { stored -> if (!stored.isPermanent) deleteList() }
        }
        handOn()
    }

    /**
     * Clear Collected (iOS `CollectedItems.clear`): every ticked item goes, each sent as a deletion first, and the
     * list is no longer complete. Returns how many went. Not on a view-only copy.
     */
    public suspend fun clearCollected(list: ClearList): Int =
        engine.localEdit {
            if (!isMine(list)) return@localEdit 0
            val current = store.list(list.key)?.takeIf { !it.isSharedViewer } ?: return@localEdit 0
            // Clearing follows the rules on a shared list ("Members can clear ticked items"); the server judges it again (D20).
            val collected = store.items(current.key).filter { it.isChecked && engine.canRemove(it, current) }
            if (collected.isEmpty()) return@localEdit 0
            handOver(current, collected)
            engine.itemsWillBeCleared(collected, current)
            val written =
                store.edit(current.key) { stored ->
                    collected.forEach { deleteItem(it.id) }
                    stored.copy(completedAt = null, updatedAt = clock()).asStored().also { saveList(it) }
                } ?: return@localEdit 0
            engine.listEdited(written)
            collected.size
        }

    /**
     * Finish on a permanent list (iOS `PermanentListCycle.archiveTripAndClear`, ModelsList.swift:468-500): a dated
     * copy of what was collected goes to the archive ("Groceries · 29 Oct 2026", archived as Completed, a new personal
     * list backed up by the signed-in account), then the collected items are cleared from the list as Clear Collected
     * clears them, each sent as a deletion first on a shared list. Only a permanent list this user can edit; null,
     * with nothing written, when nothing was collected. [zone] and [locale] write the date as the person reads it.
     */
    public suspend fun archiveTripAndClear(
        list: ClearList,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): ClearList? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val current = store.list(list.key)?.takeIf { it.isPermanent && !it.isSharedViewer } ?: return@localEdit null
            val now = clock()
            val trip =
                PermanentListCycle.archiveTripAndClear(current, store.items(current.key), now, backupScope(), zone, locale, now)
                    ?: return@localEdit null
            val cleared = store.items(current.key).filter { it.id in trip.clearedItemIds && engine.canRemove(it, current) }
            engine.itemsWillBeCleared(cleared, current)
            store.insertList(trip.archive, trip.archivedItems)
            engine.listEdited(trip.archive)
            val written =
                store.edit(current.key) { stored ->
                    cleared.forEach { deleteItem(it.id) }
                    stored.copy(completedAt = null, updatedAt = now).asStored().also { saveList(it) }
                }
            written?.let(engine::listEdited)
            trip.archive
        }

    /**
     * A recurring list's reset (iOS `ClearList.resetForNewCycle`, run by `NotificationService.reconcile`): what was ticked
     * before [due] is unticked, keeping the items and who's doing them (ticks since belong to the new cycle), the list
     * is no longer complete, and its reset clock moves to now. Only where it resets: a personal list, or the owner's
     * copy of a shared list, which resets it for everyone; each item it unticks goes as iOS's save observer sends it
     * (after the pause, no feed entry). Null when nothing was written.
     */
    public suspend fun resetForNewCycle(
        list: ClearList,
        due: Instant,
    ): ClearList? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val now = clock()
            val (written, unticked) =
                store.edit(list.key) { current ->
                    if (!ListSchedule.resetsHere(current) || current.isSharedViewer) return@edit null
                    val before = items()
                    val (reset, after) = ListSchedule.resetForNewCycle(current, before, due, now)
                    val unticked = after.zip(before).filter { (new, old) -> new != old }.map { (new, _) -> new.asStored(current) }
                    unticked.forEach { saveItem(it) }
                    reset.asStored().also { saveList(it) } to unticked
                } ?: return@localEdit null
            for (item in unticked) {
                // A new cycle unticks the item's other own rows too; what was bought stays bought.
                if (!item.isChecked) tickOthers(written, item, purchases = false, before = due)
                engine.itemEdited(item, written)
            }
            engine.listEdited(written)
            written
        }

    private suspend fun writeList(
        list: ClearList,
        editable: Boolean,
        change: (ClearList) -> ClearList?,
    ): ClearList? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            var old: String? = null
            val written =
                store.edit(list.key) { current ->
                    old = current.name
                    if (editable && current.isSharedViewer) return@edit null
                    val changed = change(current) ?: return@edit null
                    // The copy stays the same copy; every save marks it updated (iOS `markAsUpdated`).
                    changed
                        .copy(id = current.id, sharedAccountScope = current.sharedAccountScope, updatedAt = clock())
                        .asStored()
                        .also { saveList(it) }
                } ?: return@localEdit null
            old?.takeIf { it != written.name }?.let { renamedHere(written, it) }
            engine.listEdited(written)
            written
        }

    // Items

    /** Adds one item, sent at once on a shared list ("added" in its feed). */
    public suspend fun addItem(
        list: ClearList,
        item: ListItem,
    ): ListItem? = addItems(list) { _, _ -> listOf(item) }.firstOrNull()

    /**
     * Adds the items [make] builds from the list and its items as stored now (so new sort orders follow the last
     * one). With [announce] each is sent at once with "added" in a shared list's feed (the add bar, chips, Buy
     * Again, recipes); without, each is sent like any edit and the feed says nothing (a link's items: iOS inserts
     * them and only its save observer sends them). Nothing on a view-only copy; when [make] builds nothing, the list
     * stays as it was, in its place in Home order.
     */
    public suspend fun addItems(
        list: ClearList,
        announce: Boolean = true,
        make: (list: ClearList, items: List<ListItem>) -> List<ListItem>,
    ): List<ListItem> = add(list, announce, recipe = null, make)

    /**
     * Import Recipe's "Add n Items to …" (iOS `RecipeImportSheet.addIngredientsToList`): the ingredients [make] builds
     * are added as the add bar adds (each sent at once with "added" in a shared list's feed), and [recipe] is kept
     * with the list on this device, in the same write. Nothing, and no recipe, on a view-only copy or a list that has
     * gone.
     */
    public suspend fun addRecipe(
        list: ClearList,
        recipe: Recipe,
        make: (list: ClearList, items: List<ListItem>) -> List<ListItem>,
    ): List<ListItem> = add(list, announce = true, recipe, make)

    private suspend fun add(
        list: ClearList,
        announce: Boolean,
        recipe: Recipe?,
        make: (list: ClearList, items: List<ListItem>) -> List<ListItem>,
    ): List<ListItem> =
        engine.localEdit {
            if (!isMine(list)) return@localEdit emptyList()
            val (written, added) =
                store.edit(list.key) { current ->
                    if (current.isSharedViewer) return@edit null
                    val added = make(current, items()).map { it.asStored(current) }
                    added.forEach { saveItem(it) }
                    recipe?.let { saveRecipe(it) }
                    // The list moves in Home order only when something was added: iOS marks it updated as each item is added
                    // (`ClearList.addItem`).
                    if (added.isEmpty()) return@edit null
                    current.copy(updatedAt = clock()).asStored().also { saveList(it) } to added
                } ?: return@localEdit emptyList()
            for (item in added) if (announce) engine.itemAdded(item, written) else engine.itemEdited(item, written)
            engine.listEdited(written)
            added
        }

    /** Ticks or unticks an item (iOS `toggleChecked(by:)`); on a shared list it records who ticked it. */
    public suspend fun toggle(
        list: ClearList,
        itemId: UUID,
    ): ListItem? =
        engine.localEdit {
            val name = engine.myName
            val (written, item) =
                writeItem(list, itemId, touchesList = true) { current, item ->
                    item.withChecked(!item.isChecked, if (current.isSharedRemotely) name else null, clock())
                } ?: return@localEdit null
            // Before anything is sent, so this never gives a send time to finish early.
            tickOthers(written, item)
            engine.itemToggled(item, written)
            engine.listEdited(written)
            item
        }

    /** Every row of [item]'s, as they are now: taken before a tick that can be undone. Empty for an ordinary item. */
    public suspend fun rowsOf(item: ListItem): List<Pair<ListKey, ListItem>> {
        val identity = item.sameItemId ?: item.id
        val family =
            store.visibleItems(auth.accountScope).first().flatMap { (key, held) ->
                held.filter { (it.sameItemId ?: it.id) == identity }.map { key to it }
            }
        return if (family.size < 2) emptyList() else family
    }

    /**
     * Undoes a tick of [itemId] that made rows [done]: every row it changed goes back to what [was] says ([rowsOf], taken
     * before it), and the purchase with them ([SameItem.undo]). A row that already disagreed is left alone.
     */
    public suspend fun undoTick(
        list: ClearList,
        itemId: UUID,
        was: List<Pair<ListKey, ListItem>>,
        done: Boolean,
    ): ListItem? {
        if (was.isEmpty()) return setChecked(list, itemId, !done)
        return engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val now = rowsOf(was.first().second).mapNotNull { (key, row) -> store.list(key)?.let { it to row } }
            val changed = was.filter { it.second.isChecked != done }.map { it.second.id.toString() }
            val plan =
                SameItem.undo(
                    now.map { (held, row) -> SameItem.row(row, held.isSharedRemotely, ListAdd.recordsPurchases(held)) },
                    changed,
                    done,
                )
            var primary: ListItem? = null
            for ((held, row) in now) {
                if (row.id.toString() !in plan.changed) continue
                val old = was.first { it.second.id == row.id }.second
                val (written, item) =
                    store.edit(held.key) { current ->
                        val stored = item(row.id) ?: return@edit null
                        val at = old.checkedAt ?: clock()
                        val item = stored.withChecked(old.isChecked, old.checkedBy, at).asStored(current)
                        saveItem(item)
                        current.copy(updatedAt = clock()).asStored().also { saveList(it) } to item
                    } ?: continue
                engine.itemToggled(item, written)
                engine.listEdited(written)
                if (item.id == itemId) primary = item
            }
            now.firstOrNull { it.second.id.toString() == plan.purchaseRow }?.let { (held, row) ->
                purchased(held, row.copy(isChecked = plan.purchase == "record"))
            }
            primary
        }
    }

    /**
     * After [item] on [list] was ticked or unticked, one item in several lists follows ([SameItem.tick]): the other rows on
     * the person's own lists, never a shared list's, and the purchase once.
     */
    private suspend fun tickOthers(
        list: ClearList,
        item: ListItem,
        purchases: Boolean = true,
        /** A reset: only the rows ticked before it follow. */
        before: Instant? = null,
    ) {
        val identity = item.sameItemId ?: item.id
        val family =
            store.visibleItems(auth.accountScope).first().flatMap { (key, held) ->
                held.filter { (it.sameItemId ?: it.id) == identity }.map { key to it }
            }
        if (family.size < 2) return
        val rows = family.mapNotNull { (key, row) -> store.list(key)?.let { it to row } }
        val state =
            rows.map { (held, row) ->
                val ticked = if (row.id == item.id) !item.isChecked else row.isChecked
                SameItem.row(row, held.isSharedRemotely, ListAdd.recordsPurchases(held)).copy(done = ticked)
            }
        val tick = SameItem.tick(state, item.id.toString(), item.isChecked)
        for ((other, row) in rows) {
            if (row.id == item.id || row.id.toString() !in tick.changed) continue
            if (before != null && (row.checkedAt ?: Instant.MIN) >= before) continue
            val (written, changed) =
                store.edit(other.key) { current ->
                    val stored = item(row.id) ?: return@edit null
                    val changed = stored.withChecked(item.isChecked, null, clock()).asStored(current)
                    saveItem(changed)
                    current.copy(updatedAt = clock()).asStored().also { saveList(it) } to changed
                } ?: continue
            engine.itemToggled(changed, written)
            engine.listEdited(written)
        }
        if (!purchases) return
        val (held, row) = rows.firstOrNull { it.second.id.toString() == tick.purchaseRow } ?: return
        purchased(held, row.copy(isChecked = tick.purchase == "record"))
    }

    /**
     * Collects ([checked]) or uncollects an item only if it isn't already (shopping mode's swipes; iOS `checkItem` and
     * `uncheckItem` guard on the item's state), so a tick a collaborator made meanwhile is never undone. Sent and
     * attributed as [toggle] sends it. Null when nothing changed.
     *
     * With [signedOnPersonalLists] a tick on a personal list is signed with the user's name too: combined shopping
     * signs every list's ticks (iOS hands `myName` to every source, ViewsCombinedShoppingModeView.swift:203,
     * ModelsCombinedSession.swift:87-95), so the list's row reads "Collected by Sam" afterwards.
     */
    public suspend fun setChecked(
        list: ClearList,
        itemId: UUID,
        checked: Boolean,
        signedOnPersonalLists: Boolean = false,
    ): ListItem? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val name = engine.myName
            val (written, item) =
                store.edit(list.key) { current ->
                    if (current.isSharedViewer) return@edit null
                    val item = item(itemId)?.takeIf { it.isChecked != checked } ?: return@edit null
                    val signed = current.isSharedRemotely || signedOnPersonalLists
                    val changed = item.withChecked(checked, if (signed) name else null, clock()).asStored(current)
                    saveItem(changed)
                    current.copy(updatedAt = clock()).asStored().also { saveList(it) } to changed
                } ?: return@localEdit null
            // Before anything is sent, so this never gives a send time to finish early.
            tickOthers(written, item)
            engine.itemToggled(item, written)
            engine.listEdited(written)
            item
        }

    /**
     * A tap on the shopping notification's row (iOS `ExtensionItemMutation.apply` on a queued `ToggleQueueItem`, which
     * `CompanionInboxApplier.processToggles` runs, ServicesExtensionItemMutation.swift): the item takes the tap's state,
     * ticked at the moment of the tap and, on a shared list, signed with the user's name once it has loaded, and the
     * list is marked updated. On a shared list it obeys the List Rules first (iOS bug 1.54, docs/widgets/DESIGN.md W11): a tick
     * the rules refuse changes nothing (the caller still acknowledges it), one that needs approval is sent as an in-app tick is
     * ([SharedListSyncEngine.pushItem]) and shows as waiting. An allowed change goes as iOS's save observer sends such a change:
     * after the pause, with nothing in the list's feed ([SharedListSyncEngine.itemEdited]). Returns the item before and after; null when
     * nothing applies (another list's item, a view-only copy, gone).
     */
    public suspend fun applyCompanionToggle(
        list: ClearList,
        toggle: ToggleRequest,
    ): Pair<ListItem, ListItem>? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val itemId = Ids.parse(toggle.itemId) ?: return@localEdit null
            val name = engine.myDisplayNameIfLoaded
            // The List Rules decide first (docs/widgets/DESIGN.md W11): the tap is applied only as far as the person may do it.
            val actor = engine.itemActor(list)
            var holds = false
            val (written, change) =
                store.edit(list.key) { current ->
                    val item = item(itemId) ?: return@edit null
                    val (updated, touched) = CompanionToggle.apply(toggle, item, current, name, clock(), actor) ?: return@edit null
                    holds = CompanionToggle.tickOutcome(toggle, item, current, actor) == TickOutcome.PENDING
                    val changed = updated.asStored(current)
                    saveItem(changed)
                    touched.asStored().also { saveList(it) } to (item to changed)
                } ?: return@localEdit null
            if (change.first.isChecked != change.second.isChecked) tickOthers(written, change.second)
            // A tick that waits for approval goes up as an in-app tick does, so it shows as waiting at once (no feed entry, as ever).
            if (holds) engine.pushItem(change.second, written) else engine.itemEdited(change.second, written)
            engine.listEdited(written)
            change
        }

    /**
     * Crosses an item out or restores it (iOS `ListDetailView.toggleCrossOut`, docs/plans/designs/M2-cross-out.md §5.1;
     * `ListItem.toggledCrossedOut`): signed with the user's name on a shared list (as a tick is), unsigned on a personal
     * one, and sent at once with no feed entry (decision D8), as a chip's bump is. A collected item, a view-only copy or a
     * gone item: nothing changes, null.
     */
    public suspend fun toggleCrossedOut(
        list: ClearList,
        itemId: UUID,
    ): ListItem? =
        engine.localEdit {
            if (!isMine(list)) return@localEdit null
            val name = engine.myName
            val (written, item) =
                store.edit(list.key) { current ->
                    if (current.isSharedViewer) return@edit null
                    val item = item(itemId)?.takeIf { !it.isChecked } ?: return@edit null
                    val changed = item.toggledCrossedOut(current, name, clock()).asStored(current)
                    saveItem(changed)
                    current.copy(updatedAt = clock()).asStored().also { saveList(it) } to changed
                } ?: return@localEdit null
            engine.pushItem(item, written)
            engine.listEdited(written)
            item
        }

    /**
     * One more of an item already on the list (a chip or the More sheet; iOS `addOrIncrement`), sent at once. A crossed-out
     * one comes back instead (iOS `bumpOrRestore`, [ListAdd.bumped]).
     */
    public suspend fun bump(
        list: ClearList,
        itemId: UUID,
    ): ListItem? =
        engine.localEdit {
            val (written, item) = writeItem(list, itemId, touchesList = true) { _, item -> ListAdd.bumped(item) } ?: return@localEdit null
            engine.pushItem(item, written)
            engine.listEdited(written)
            item
        }

    /**
     * Any other change to an item (Item Details: name, amount, aisle, price, notes …), applied to the item as stored now.
     * A linked row of one's own lists holds no price of its own (V2 A12): [change] sees its item's price and budget amount,
     * and a new one goes to that item. Every write of a price to a row that may be linked comes through here.
     */
    public suspend fun editItem(
        list: ClearList,
        itemId: UUID,
        change: (ListItem) -> ListItem,
    ): ListItem? =
        engine.localEdit {
            val main = pricedBy(list, itemId)
            var priced: ListItem? = null
            val (written, item) =
                writeItem(list, itemId, touchesList = false) { _, item ->
                    if (main == null) return@writeItem change(item)
                    val seen = item.withPricesOf(main.second)
                    val next = change(seen)
                    if (next.withPricesOf(seen) != next) priced = next
                    next.withPricesOf(item)
                } ?: return@localEdit null
            val wanted = priced
            if (main != null && wanted != null) {
                writeItem(main.first, main.second.id, touchesList = false) { _, held -> held.withPricesOf(wanted) }
                    ?.let { (held, changed) -> engine.itemEdited(changed, held) }
            }
            engine.itemEdited(item, written)
            item
        }

    /** The list and row whose price the row [itemId] on [list] shows ([SameItem.amountRow]); null when it holds its own. */
    private suspend fun pricedBy(
        list: ClearList,
        itemId: UUID,
    ): Pair<ClearList, ListItem>? {
        if (list.isSharedRemotely) return null
        val target = store.items(list.key).firstOrNull { it.id == itemId }?.sameItemId ?: return null
        val (key, main) =
            store.visibleItems(auth.accountScope).first().firstNotNullOfOrNull { (key, held) ->
                held.firstOrNull { it.id == target }?.let { key to it }
            } ?: return null
        return store.list(key)?.let { it to main }
    }

    // Who's getting what (iOS `ListDetailView.assign`, `applyAssignments`, ViewsListDetailView.swift:1966-1992)

    /**
     * Gives an item to [person], or to nobody with null (the row's person button, its long-press menu, Item Details'
     * "Who's getting it"; iOS `assign`), and updates the list. On a shared list the item goes at once with `claimed`,
     * `assigned` (and the name) or `unassigned` in its feed, and a member it's given to is told after the `given` pause
     * ([SharedListSyncEngine.itemAssigned]). Not on a view-only copy.
     */
    public suspend fun assign(
        list: ClearList,
        itemId: UUID,
        person: AssignablePerson?,
    ): ListItem? =
        engine.localEdit {
            val (written, item) = writeItem(list, itemId, touchesList = true) { _, item -> item.assigned(person) } ?: return@localEdit null
            engine.itemAssigned(item, written)
            engine.listEdited(written)
            item
        }

    /**
     * Gives several items out at once (Share Out, Take Turns, "Clear Who's Getting What"; iOS `applyAssignments`): each
     * item [plan] names goes to its person, or to nobody with null. Only the items it changes are written, each sent
     * with no feed entry ([SharedListSyncEngine.itemsAssigned]), and the list is updated only if one changed. Returns
     * them. Not on a view-only copy.
     */
    public suspend fun assignAll(
        list: ClearList,
        plan: Map<UUID, AssignablePerson?>,
    ): List<ListItem> =
        engine.localEdit {
            if (!isMine(list)) return@localEdit emptyList()
            val (written, changed) =
                store.edit(list.key) { current ->
                    if (current.isSharedViewer) return@edit null
                    val changed =
                        ListDetail.uniqueById(items()).filter { it.id in plan }.mapNotNull { item ->
                            item.assigned(plan.getValue(item.id)).asStored(current).takeIf { it != item }
                        }
                    changed.forEach { saveItem(it) }
                    val written = if (changed.isEmpty()) current else current.copy(updatedAt = clock()).asStored().also { saveList(it) }
                    written to changed
                } ?: return@localEdit emptyList()
            if (changed.isEmpty()) return@localEdit changed
            engine.itemsAssigned(changed, written)
            engine.listEdited(written)
            changed
        }

    /**
     * Gives an item its photo, or takes it away with null (Item Details' Add Photo and Remove Photo). The engine has
     * nothing to send: a photo stays on this device (iOS `photoData` isn't one of the `SyncedItemFields`, so its save
     * observer's push of the item sends no change). False when nothing was written: the item or its list has gone, or
     * the list is view-only.
     */
    public suspend fun setPhoto(
        list: ClearList,
        itemId: UUID,
        photo: ByteArray?,
    ): Boolean {
        if (!isMine(list)) return false
        return store.edit(list.key) { current ->
            if (current.isSharedViewer || item(itemId) == null) return@edit false
            if (photo != null) savePhoto(itemId, photo) else deletePhoto(itemId)
            true
        } ?: false
    }

    /**
     * Drag to reorder within an aisle (iOS `ListViewSafety.reorder`): the ids the person saw move, reconciled with
     * the items as stored now ([ListDetail.reorder]). Returns the items whose place changed.
     */
    public suspend fun reorder(
        list: ClearList,
        category: AisleCategory,
        renderedIds: List<UUID>,
        from: Set<Int>,
        to: Int,
    ): List<ListItem> =
        engine.localEdit {
            if (!isMine(list)) return@localEdit emptyList()
            val (written, moved) =
                store.edit(list.key) { current ->
                    val items = items()
                    if (current.isSharedViewer || from.isEmpty() || from.any { it !in renderedIds.indices } || to !in 0..renderedIds.size) {
                        return@edit null
                    }
                    val moved = ListDetail.reorder(current, items, category, renderedIds, from, to).map { it.asStored(current) }
                    moved.forEach { saveItem(it) }
                    current.copy(updatedAt = clock()).asStored().also { saveList(it) } to moved
                } ?: return@localEdit emptyList()
            moved.forEach { engine.itemEdited(it, written) }
            engine.listEdited(written)
            moved
        }

    /**
     * Deletes an item (Item Details' Delete): on a shared list the deletion is sent first
     * ([SharedListSyncEngine.itemWillBeDeleted]). Not on a view-only copy.
     */
    public suspend fun deleteItem(
        list: ClearList,
        itemId: UUID,
    ): Boolean = deleteItem(list, itemId, evenIfViewOnly = false)

    /**
     * The end of an item's Undo window (iOS `ListViewSafety.commitPendingDelete`): the item the person deleted goes,
     * even if the list became view-only during the window (made a viewer, or access lost). A view-only copy's
     * deletion is then never sent: the engine restarts the list's pull, so the next (full) pull brings the server's
     * item back, as on iOS.
     */
    public suspend fun commitPendingDelete(
        list: ClearList,
        itemId: UUID,
    ): Boolean = deleteItem(list, itemId, evenIfViewOnly = true)

    private suspend fun deleteItem(
        list: ClearList,
        itemId: UUID,
        evenIfViewOnly: Boolean,
    ): Boolean =
        engine.localEdit {
            if (!isMine(list)) return@localEdit false
            val current = store.list(list.key)?.takeIf { evenIfViewOnly || !it.isSharedViewer } ?: return@localEdit false
            val item = store.items(current.key).firstOrNull { it.id == itemId } ?: return@localEdit false
            // Every removal follows the item rules (D20); the Undo window's end commits what the person was allowed to start.
            if (!evenIfViewOnly && !engine.canRemove(item, current)) return@localEdit false
            handOver(current, listOf(item))
            engine.itemWillBeDeleted(item, current)
            val written =
                store.edit(current.key) { stored ->
                    deleteItem(itemId)
                    stored.copy(updatedAt = clock()).asStored().also { saveList(it) }
                } ?: return@localEdit false
            engine.listEdited(written)
            true
        }

    private suspend fun writeItem(
        list: ClearList,
        itemId: UUID,
        touchesList: Boolean,
        change: (ClearList, ListItem) -> ListItem,
    ): Pair<ClearList, ListItem>? {
        if (!isMine(list)) return null
        return store.edit(list.key) { current ->
            if (current.isSharedViewer) return@edit null
            val item = item(itemId) ?: return@edit null
            val changed = change(current, item).copy(id = item.id).asStored(current)
            saveItem(changed)
            val written = if (touchesList) current.copy(updatedAt = clock()).asStored().also { saveList(it) } else current
            written to changed
        }
    }
}

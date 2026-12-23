package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.data.inbox.InboxMeaningStore
import com.mwbm.clearlist.core.data.inbox.InboxPlaces
import com.mwbm.clearlist.core.data.inbox.isKeptPrivate
import com.mwbm.clearlist.core.featureslogic.CaptureContext
import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.CivilDate
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationInput
import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.Habit
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.KeptItem
import com.mwbm.clearlist.core.featureslogic.ListDetailChoice
import com.mwbm.clearlist.core.featureslogic.ListProfile
import com.mwbm.clearlist.core.featureslogic.ListPurpose
import com.mwbm.clearlist.core.featureslogic.PurposeItem
import com.mwbm.clearlist.core.featureslogic.RelatedCluster
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.everydayWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

// What a list is for, the list suggested for related things kept together, and one thing shown in several lists
// (ARCHITECTURE A12). Everything here is suggested: nothing is made or changed without the person's tap.

/** What an item's facts say it is about. */
private fun factsOf(item: ListItem): ItemFacts? = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts

/** A purpose from what is in the list: the words most items share, at most three. Null when nothing is shared. */
public fun suggestedPurpose(items: List<ListItem>): String? = purposeFrom(items.map { factsOf(it)?.concepts.orEmpty() })

/** [suggestedPurpose] over each item's own concepts (iOS `ListPurpose.suggestedPurpose`, on ListPurposeSuggestionVectors.json). */
internal fun purposeFrom(concepts: List<List<String>>): String? =
    concepts
        .flatMap { item -> item.distinct().map { it.lowercase() } }
        .groupingBy { it }
        .eachCount()
        .filter { it.value >= 2 }
        .entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy(byBytes) { it.key })
        .take(3)
        .joinToString(", ") { it.key }
        .take(MAX_PURPOSE)
        .ifEmpty { null }

private val byBytes = Comparator<String> { a, b -> compareUtf8(a, b) }

/**
 * Unsigned lexicographic order of the two strings' UTF-8 bytes. Written out: `java.util.Arrays.compareUnsigned` needs
 * API 33.
 */
internal fun compareUtf8(
    a: String,
    b: String,
): Int {
    val x = a.toByteArray()
    val y = b.toByteArray()
    for (i in 0 until minOf(x.size, y.size)) {
        val by = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
        if (by != 0) return by
    }
    return x.size - y.size
}

private const val MAX_PURPOSE = 280

/** Every list this account sees, archived ones too. */
private suspend fun ListStore.everyList(scope: String): List<ClearList> = activeLists(scope).first() + archivedLists(scope).first()

/** Every plain row that shows another item, with the list it is on. */
internal suspend fun ListStore.placeRows(scope: String): List<Pair<ClearList, ListItem>> {
    val items = visibleItems(scope).first()
    if (items.values.none { rows -> rows.any { it.sameItemId != null } }) return emptyList()
    return everyList(scope).flatMap { list -> items[list.key].orEmpty().filter { it.sameItemId != null }.map { list to it } }
}

/** Whether [item] shows, or is shown, in another list. */
public suspend fun ListStore.isLinked(
    item: ListItem,
    scope: String,
): Boolean = item.sameItemId != null || visibleItems(scope).first().values.any { rows -> rows.any { it.sameItemId == item.id } }

/** Marks a sort as reversed; "+" otherwise. */
private const val DESCENDING = "-"

public class ListExtras(
    private val store: ListStore,
    private val repository: ListRepository,
    private val prefs: PreferenceStore,
    private val account: () -> String,
) {
    public fun isKept(list: ClearList): Boolean = isKeptPrivate(list, account())

    // What each row shows of its item's details (iOS `ListDetails` and `ListDetailChoice`, UtilitiesListDetails.swift).

    /** The names of the details chosen for [list]'s rows, at most two; kept on this phone. */
    public fun detailRows(list: UUID): List<String> =
        prefs
            .getString(detailsKey(list))
            ?.split('\n')
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    /** Chooses or drops a name; a third takes the oldest one's place. */
    public fun toggleDetailRow(
        list: UUID,
        name: String,
    ): List<String> {
        val rows = detailRows(list)
        val plain = ItemFacts.plain(name)
        val next =
            if (rows.any { ItemFacts.plain(it) == plain }) {
                rows.filterNot { ItemFacts.plain(it) == plain }
            } else {
                (rows + name).takeLast(ItemDetailsLayout.MAX_ROW_DETAILS)
            }
        if (next.isEmpty()) prefs.remove(detailsKey(list)) else prefs.putString(detailsKey(list), next.joinToString("\n"))
        return next
    }

    /** An item's details as they are compared: its price counts as a detail, though the app keeps it elsewhere. */
    public fun compared(
        item: ListItem,
        priceName: String,
        currency: String,
    ): ItemFacts {
        val facts = factsOf(item) ?: ItemFacts()
        val price =
            item
                .detailBuiltIns(BuiltInNames(price = priceName), currency, isPlan = false)
                .firstOrNull { it.slot == ItemDetailsLayout.Slot.PRICE }
                ?.value ?: return facts
        if (facts.fields.any { ItemFacts.plain(it.label) == ItemFacts.plain(priceName) }) return facts
        return facts.setField(priceName, price) ?: facts
    }

    /** The names the items use, the most common first. */
    public fun detailNames(
        items: List<ListItem>,
        priceName: String,
        currency: String,
    ): List<String> =
        ItemDetailsLayout
            .suggestedLabels(ItemFacts(), items.map { compared(it, priceName, currency) }, emptyList())
            .map { it.label }

    /** The chosen details [item] has, in the chosen order. */
    public fun rowFields(
        item: ListItem,
        chosen: List<String>,
        priceName: String,
        currency: String,
    ): List<ItemFacts.Field> {
        if (chosen.isEmpty()) return emptyList()
        val facts = compared(item, priceName, currency)
        val shown = ItemDetailsLayout.rowDetails(listOf(facts), chosen).firstOrNull().orEmpty()
        return shown.filterNotNull().mapNotNull { one -> facts.fields.firstOrNull { it.id == one.id } }
    }

    /** The rows, the order and its direction chosen for [list]; kept on this phone. */
    public fun detailChoice(list: UUID): ListDetailChoice {
        val sort = prefs.getString(sortKey(list))
        return ListDetailChoice(
            rows = detailRows(list),
            sort = sort?.drop(1),
            descending = sort?.startsWith(DESCENDING) == true,
        )
    }

    public fun setDetailSort(
        list: UUID,
        sort: String?,
        descending: Boolean,
    ) {
        if (sort == null) {
            prefs.remove(sortKey(list))
        } else {
            prefs.putString(sortKey(list), (if (descending) DESCENDING else "+") + sort)
        }
    }

    /** "Show as Usual". */
    public fun resetDetails(list: UUID) {
        prefs.remove(detailsKey(list))
        prefs.remove(sortKey(list))
    }

    private fun detailsKey(list: UUID) = "clearlist.listDetails.$list"

    private fun sortKey(list: UUID) = "${detailsKey(list)}.sort"

    /** Whether "What This List Is For" is offered (iOS `ListPurposeSheet.offered`). */
    public fun offersPurpose(list: ClearList): Boolean =
        !list.isTemplate && !list.isGroup && !list.isTripNode && !isKept(list) && (!list.isSharedViewer || !list.purpose.isNullOrEmpty())

    /** Whether the purpose was accepted from a suggestion rather than written. */
    public fun purposeWasSuggested(list: ClearList): Boolean =
        !list.purpose.isNullOrEmpty() && prefs.getString(purposeKey(list.id)) == list.purpose

    public suspend fun setPurpose(
        list: ClearList,
        text: String,
        suggested: Boolean,
    ) {
        val clean = text.replace(Regex("\\s+"), " ").trim().take(MAX_PURPOSE)
        if (suggested) prefs.putString(purposeKey(list.id), clean) else prefs.remove(purposeKey(list.id))
        // "" says it was taken away.
        repository.editList(list) { it.copy(purpose = clean) }
    }

    // One thing in several lists (iOS `ItemPlaces`, ServicesItemPlaces.swift): it lives in one place, and another list holds a
    // plain row that points to it.

    /** Where else the item shows, or where its details are kept. */
    public data class Places(
        /** The lists with a plain row for this item. */
        val alsoIn: List<String> = emptyList(),
        /** For a plain row: the list the item's details are in. */
        val keptIn: String? = null,
    )

    /** Each row's [Places], for every item that shows, or is shown, somewhere else (iOS `ItemPlaces.lines`). */
    public fun placeLines(): Flow<Map<UUID, Places>> {
        val scope = account()
        return combine(store.visibleItems(scope), store.activeLists(scope), store.archivedLists(scope)) { items, active, archived ->
            val rows = (active + archived).flatMap { list -> items[list.key].orEmpty().map { list.name to it } }
            // A trip's stops are in neither: the list an item is kept in is looked up by its key.
            val targets = rows.mapNotNull { it.second.sameItemId }.toSet()
            val known = (active + archived).map { it.key }.toSet()
            val stops =
                items.filter { (key, held) -> key !in known && held.any { it.id in targets } }.flatMap { (key, held) ->
                    val name = store.list(key)?.name ?: return@flatMap emptyList()
                    held.map { name to it }
                }
            val holder = (rows + stops).associate { (name, item) -> item.id to name }
            val shown = rows.filter { it.second.sameItemId != null }.groupBy({ it.second.sameItemId }, { it.first })
            (rows + stops)
                .mapNotNull { (_, item) ->
                    val target = item.sameItemId
                    val places =
                        if (target != null) {
                            holder[target]?.let { Places(keptIn = it) }
                        } else {
                            shown[item.id]?.let { Places(alsoIn = it.sorted()) }
                        }
                    places?.let { item.id to it }
                }.toMap()
        }
    }

    /** For each plain row whose item is still here: that item's details, which say whether the row has passed too. */
    public fun keptFacts(): Flow<Map<UUID, String>> =
        store.visibleItems(account()).map { items ->
            val all = items.values.flatten()
            val byId = all.associateBy { it.id }
            all.mapNotNull { row -> byId[row.sameItemId]?.let { row.id to it.factsJson.orEmpty() } }.toMap()
        }

    public suspend fun places(item: ListItem): Places {
        val target = item.sameItemId ?: return placeLines().first()[item.id] ?: Places()
        // A row the screen made a moment ago may not be stored yet: look up where its item is.
        val items = store.visibleItems(account()).first()
        val key = items.entries.firstOrNull { entry -> entry.value.any { it.id == target } }?.key
        return Places(keptIn = key?.let { store.list(it) }?.name)
    }

    /** The lists [item], on [from], can also be shown in or moved to: ordinary lists and projects, most recently used first. */
    public suspend fun targets(
        from: ClearList,
        item: ListItem,
    ): List<ClearList> {
        val scope = account()
        val holding =
            store
                .placeRows(scope)
                .filter { it.second.sameItemId == item.id }
                .map { it.first.id }
                .toSet()
        return store
            .activeLists(scope)
            .first()
            .filter {
                it.id != from.id &&
                    it.id !in holding &&
                    !it.isGroup &&
                    !it.isItinerary &&
                    !it.isTripNode &&
                    !it.isTemplate &&
                    !it.isArchived &&
                    !isKept(it) &&
                    repository.mayAdd(it)
            }.sortedByDescending { it.updatedAt }
    }

    /**
     * Shows [item] in [target] too. A shared list gets only the parts in [keep], and never the notes, the photo, the price or
     * where a photo was taken. Null when it can't be added there.
     */
    public suspend fun showIn(
        item: ListItem,
        target: ClearList,
        keep: Set<String> = emptySet(),
    ): ListItem? {
        if (item.sameItemId != null || !repository.mayAdd(target)) return null
        val facts = if (target.isSharedRemotely) factsOf(item)?.sharedCopy(keep)?.takeUnless { it.isEmpty } else null
        val row =
            ListItem(id = UUID.randomUUID(), name = item.name, emoji = item.emoji, sameItemId = item.id, factsJson = facts?.stored)
                .copy(isChecked = SameItem.startsDone(item.isChecked, target.isSharedRemotely))
        return repository
            .addItems(target) { _, existing -> listOf(row.copy(sortOrder = next(existing))) }
            .firstOrNull()
    }

    /** What to say after removing [item] from its list, when it is still somewhere else: those lists' names. */
    public suspend fun stillIn(item: ListItem): List<String> = places(item).let { it.keptIn?.let(::listOf) ?: it.alsoIn }

    // Moving out of "Kept for later"

    public data class Move(
        val item: ListItem,
        val from: ClearList,
        val to: ClearList,
        /** In a shared list: the copy that was made. The original stays until Undo can no longer be asked for. */
        val copy: ListItem? = null,
    )

    /** A private list takes the item itself; a shared one a copy of the name and the parts in [keep]. */
    public suspend fun move(
        item: ListItem,
        from: ClearList,
        to: ClearList,
        keep: Set<String> = emptySet(),
    ): Move? {
        if (from.id == to.id || !repository.mayAdd(to)) return null
        if (to.isSharedRemotely) return showIn(item, to, keep)?.let { Move(item, from, to, it) }?.also(::learn)
        // The same item under the same id: it changes list, with its photo and its places.
        val added = repository.addItems(to, announce = false) { _, existing -> listOf(item.copy(sortOrder = next(existing))) }
        return Move(item, from, to).takeIf { added.isNotEmpty() }?.also(::learn)
    }

    private fun destination(list: ClearList) = Destination(false, InboxPlaces.kindOf(list), list.id.toString())

    private fun meaning(item: ListItem) = CaptureMeaning.of(factsOf(item) ?: ItemFacts(), item.name)

    /** The person placed it themselves: things like it are learned to go there, once (iOS `ListPurposeModel.done`). */
    private fun learn(move: Move) {
        val today = CivilDate.day(TripTime.localDate(Instant.now(), ZoneId.systemDefault())) ?: return
        FilingMemory(prefs, account()).moved(meaning(move.item), move.item.id, destination(move.from), destination(move.to), today)
    }

    public suspend fun undo(move: Move) {
        FilingMemory(prefs, account()).unmoved(meaning(move.item), destination(move.to))
        val copy = move.copy
        if (copy != null) {
            repository.deleteItem(move.to, copy.id)
        } else {
            repository.addItems(move.from, announce = false) { _, _ -> listOf(move.item) }
        }
    }

    private fun next(items: List<ListItem>): Int = (items.maxOfOrNull { it.sortOrder } ?: -1) + 1

    /** For each thing kept, where it most likely goes: only what the filing rules would preselect. Nothing is moved. */
    public suspend fun best(kept: ClearList): Map<UUID, ClearList> {
        if (!isKept(kept)) return emptyMap()
        val scope = account()
        val lists = store.activeLists(scope).first()
        val items = store.visibleItems(scope).first()
        val memory = FilingMemory(prefs, scope)
        val places = InboxPlaces(lists, scope, repository::mayAdd)
        val containers =
            DestinationSuggest.eligible(places.containers).filter {
                (it.kind == "list" || it.kind == "project") && it.id != kept.id.toString()
            }
        val profiles =
            profiles(
                lists.filter { list ->
                    containers.any { it.id == list.id.toString() }
                },
                items,
                memory,
            )
        val learned = InboxMeaningStore(prefs, scope).state
        val rules = memory.rules.map { it.rule }
        val today = TripTime.localDate(Instant.now(), ZoneId.systemDefault())
        return items[kept.key]
            .orEmpty()
            .filter { !it.isChecked }
            .mapNotNull { item ->
                val result =
                    DestinationSuggest.suggest(
                        DestinationInput(
                            type = "notSure",
                            title = item.name,
                            containers = containers,
                            today = today,
                            capture =
                                CaptureContext(
                                    meaning = CaptureMeaning.of(factsOf(item) ?: ItemFacts(), item.name),
                                    rules = rules,
                                    profiles = profiles,
                                    account = scope,
                                    learned = learned,
                                ),
                        ),
                    )
                val id =
                    result.suggestions
                        .firstOrNull()
                        ?.id
                        .takeIf { result.preselect }
                lists.firstOrNull { it.id.toString() == id }?.let { item.id to it }
            }.toMap()
    }

    private fun profiles(
        lists: List<ClearList>,
        items: Map<ListKey, List<ListItem>>,
        memory: FilingMemory,
    ): List<ListProfile> {
        val since = Habit.since(memory.chosen)
        val keptUnder = memory.keptUnder
        val about = memory.about
        return lists.map { list ->
            ListPurpose.profile(
                list.id.toString(),
                list.name,
                list.purpose,
                items[list.key].orEmpty().sortedByDescending { it.createdAt }.map { item ->
                    val facts = factsOf(item)
                    val id = item.id.toString()
                    PurposeItem(item.name, facts?.type, facts?.concepts.orEmpty(), id in since, keptUnder[id].orEmpty(), since[id])
                },
                list.listType.everydayWords,
                about?.words(list.id.toString(), list.name),
            )
        }
    }

    // A list suggested for what is kept

    public data class Cluster(
        val key: String,
        /** What they share, in the items' own words: the reason, and the list's name to start with. */
        val shared: String,
        val items: List<ListItem>,
    )

    public data class Made(
        val list: ClearList,
        val moves: List<Move>,
    )

    public suspend fun cluster(kept: ClearList): Cluster? {
        if (!isKept(kept)) return null
        val scope = account()
        val items = store.visibleItems(scope).first()
        val own = items[kept.key].orEmpty().filter { !it.isChecked }
        val memory = FilingMemory(prefs, scope)
        val profiles = profiles(store.activeLists(scope).first().filter { it.id != kept.id }, items, memory)
        val found =
            RelatedCluster.find(
                own.map {
                    val facts = factsOf(it)
                    KeptItem(it.id.toString(), it.name, facts?.type, facts?.concepts.orEmpty(), confirmed = true)
                },
                profiles,
                memory.refused,
            ) ?: return null
        val byId = own.associateBy { it.id.toString() }
        return Cluster(found.key, found.shared, found.items.mapNotNull(byId::get))
    }

    public fun dismiss(cluster: Cluster): Unit = FilingMemory(prefs, account()).refuse(cluster.key)

    /** The new list, with the cluster's things moved into it; [undoList] takes it back. */
    public suspend fun makeList(
        kept: ClearList,
        cluster: Cluster,
    ): Made {
        val made =
            repository.createList(
                ClearList(name = cluster.shared.replaceFirstChar { it.uppercase() }, emoji = "📌"),
            )
        return Made(made, cluster.items.mapNotNull { move(it, kept, made) })
    }

    public suspend fun undoList(made: Made) {
        made.moves.forEach { undo(it) }
        // Anything added to it since stays, and so does the list.
        if (store.items(made.list.key).isEmpty()) repository.deleteList(made.list)
    }

    private fun purposeKey(list: UUID) = "clearlist.purpose.suggested.$list"
}

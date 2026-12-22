package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.keptListId
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.KeptItem
import com.mwbm.clearlist.core.featureslogic.ListPurpose
import com.mwbm.clearlist.core.featureslogic.PurposeItem
import com.mwbm.clearlist.core.featureslogic.RelatedCluster
import com.mwbm.clearlist.core.featureslogic.everydayWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.first
import java.util.UUID

// What a list is for, the list suggested for related things kept together, and one thing shown in several lists
// (ARCHITECTURE A12). Everything here is suggested: nothing is made or changed without the person's tap.

/** What an item's facts say it is about. */
private fun factsOf(item: ListItem): ItemFacts? = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts

/** A purpose from what is in the list: the words most items share. Null when nothing is shared. */
public fun suggestedPurpose(items: List<ListItem>): String? =
    items
        .flatMap { factsOf(it)?.concepts.orEmpty().distinct() }
        .groupingBy { it.lowercase() }
        .eachCount()
        .filter { it.value >= 2 }
        .entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(3)
        .joinToString(", ") { it.key }
        .ifEmpty { null }

public class ListExtras(
    private val store: ListStore,
    private val repository: ListRepository,
    private val prefs: PreferenceStore,
    private val account: () -> String,
) {
    public fun isKept(list: ClearList): Boolean = list.id == keptListId(account())

    /** Whether the purpose was accepted from a suggestion rather than written. */
    public fun purposeWasSuggested(list: ClearList): Boolean = prefs.getString(purposeKey(list.id)) == list.purpose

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

    // A list suggested for what is kept

    public data class Cluster(
        val key: String,
        /** What they share, in the items' own words: the reason, and the list's name to start with. */
        val shared: String,
        val items: List<ListItem>,
    )

    public suspend fun cluster(kept: ClearList): Cluster? {
        if (!isKept(kept)) return null
        val scope = account()
        val items = store.visibleItems(scope).first()
        val own = items[kept.key].orEmpty()
        val profiles =
            store.activeLists(scope).first().filter { it.id != kept.id }.map { list ->
                ListPurpose.profile(
                    list.id.toString(),
                    list.name,
                    list.purpose,
                    items[list.key].orEmpty().map { item ->
                        val facts = factsOf(item)
                        PurposeItem(item.name, facts?.type, facts?.concepts.orEmpty())
                    },
                    list.listType.everydayWords,
                )
            }
        val found =
            RelatedCluster.find(
                own.map {
                    val facts = factsOf(it)
                    KeptItem(it.id.toString(), it.name, facts?.type, facts?.concepts.orEmpty(), confirmed = true)
                },
                profiles,
                dismissed(),
            ) ?: return null
        val byId = own.associateBy { it.id.toString() }
        return Cluster(found.key, found.shared, found.items.mapNotNull(byId::get))
    }

    private fun dismissed(): List<String> = prefs.getString(DISMISSED)?.split('\n').orEmpty()

    public fun dismiss(cluster: Cluster): Unit = prefs.putString(DISMISSED, (dismissed() + cluster.key).takeLast(100).joinToString("\n"))

    /** The new list with the cluster's things moved into it; [undoList] takes it back. */
    public suspend fun makeList(
        kept: ClearList,
        cluster: Cluster,
    ): ClearList {
        val made =
            repository.createList(
                ClearList(name = cluster.shared.replaceFirstChar { it.uppercase() }, emoji = "📌"),
            )
        move(kept, made, cluster.items)
        return made
    }

    public suspend fun undoList(
        kept: ClearList,
        made: ClearList,
    ) {
        move(made, kept, store.visibleItems(account()).first()[made.key].orEmpty())
        repository.deleteList(made)
    }

    private suspend fun move(
        from: ClearList,
        to: ClearList,
        items: List<ListItem>,
    ) {
        repository.addItems(to, announce = false) { _, _ -> items }
        items.forEach { repository.deleteItem(from, it.id) }
    }

    // One thing in several lists: it lives in one private place, and another list holds a plain row that points to it.

    /** Where else the item shows, or where its details are kept. */
    public data class Places(
        /** The lists with a plain row for this item. */
        val alsoIn: List<String> = emptyList(),
        /** For a plain row: the list the item's details are in. */
        val keptIn: String? = null,
        /** The lists it can still be shown in. */
        val others: List<ClearList> = emptyList(),
    )

    /** "plain row id" to "canonical item id", on this device. */
    private fun links(): Map<String, String> =
        prefs.getString(linksKey())?.split('\n')?.mapNotNull { line ->
            line.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }.orEmpty().toMap()

    public suspend fun places(
        list: ClearList,
        item: ListItem,
    ): Places {
        val scope = account()
        val lists = store.activeLists(scope).first()
        val items = store.visibleItems(scope).first()

        fun holder(id: String): ClearList? = lists.firstOrNull { l -> items[l.key].orEmpty().any { it.id.toString() == id } }
        val links = links()
        val canonical = links[item.id.toString()]
        if (canonical != null) return Places(keptIn = holder(canonical)?.name)
        val rows = links.filterValues { it == item.id.toString() }.keys.mapNotNull(::holder)
        val others =
            lists.filter {
                it.id != list.id && it !in rows && !it.isGroup && !it.isItinerary && !it.isTemplate && !it.isSharedViewer && !isKept(it)
            }
        return Places(alsoIn = rows.map { it.name }, others = others)
    }

    /** A plain row in [target]: the name and nothing that could be counted twice or shared without being seen. */
    public suspend fun showIn(
        item: ListItem,
        target: ClearList,
    ) {
        val row = ListItem(id = UUID.randomUUID(), name = item.name, emoji = item.emoji)
        repository.addItems(target) { _, existing -> listOf(row.copy(sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1)) }
        val all = links() + (row.id.toString() to item.id.toString())
        prefs.putString(linksKey(), all.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }

    private fun purposeKey(list: UUID) = "clearlist.purpose.suggested.$list"

    private fun linksKey() = "clearlist.itemPlaces.${account()}"

    private companion object {
        const val DISMISSED = "clearlist.cluster.dismissed"
        const val MAX_PURPOSE = 280
    }
}

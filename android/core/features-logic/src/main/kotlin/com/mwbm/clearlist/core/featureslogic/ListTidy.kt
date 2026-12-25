package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

// How Lists keeps itself tidy (docs/groups/DESIGN.md D49; iOS `UtilitiesListTidy.swift`): which filters it offers, which lists
// fold into "Not Used Lately", and which folder it suggests. Pure, with the same answers on ios/ClearlistTests/ListTidyVectors.json.

/** A filter of Lists, in the order shown. [title] is also the name of a folder suggested for a kind. */
public enum class ListFilter(
    public val raw: String,
    public val title: String,
) {
    ALL("all", "All"),
    SHARED("shared", "Shared"),
    GROCERY("grocery", "Groceries"),
    TODO("todo", "To-Do"),
    PACKING("packing", "Packing"),
    GIFT("gift", "Gifts"),
    TRIP("trip", "Trips"),
    PROJECT("project", "Projects"),
    OTHER("other", "Other"),
}

/**
 * Lists' own lists ([pinned] and the rest) through the rules: what the filter row offers, what shows under the chosen
 * [filter], and what is folded into "Not Used Lately".
 */
public data class TidiedLists(
    val entries: List<ListTidy.Entry>,
    val filters: List<ListFilter>,
    val filter: ListFilter,
    val pinned: List<ClearList>,
    val regular: List<ClearList>,
    val quiet: List<ClearList>,
) {
    public companion object {
        public fun of(
            pinned: List<ClearList>,
            regular: List<ClearList>,
            chosen: ListFilter,
            showsProjects: Boolean,
            opens: Map<String, List<Instant>>,
            items: (ClearList) -> List<ListItem>,
            all: List<ClearList>,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): TidiedLists {
            val lists = pinned + regular
            val entries = lists.map { ListTidy.entry(it, showsProjects) }
            val filters = ListTidy.filters(entries)
            val filter = if (chosen in filters) chosen else ListFilter.ALL
            val quiet =
                ListTidy
                    .quiet(
                        lists,
                        now,
                        lastUsed = { maxOf(it.updatedAt, opens[it.id.toString()]?.maxOrNull() ?: it.updatedAt) },
                        stays = { ListTidy.stays(it, items(it), all, now, zone) },
                    ).mapTo(HashSet()) { it.id }
            val shown = lists.zip(entries).filter { it.second.matches(filter) }.mapTo(HashSet()) { it.first.id }
            return TidiedLists(
                entries,
                filters,
                filter,
                pinned = pinned.filter { it.id in shown },
                regular = regular.filter { it.id in shown && it.id !in quiet },
                quiet = regular.filter { it.id in shown && it.id in quiet },
            )
        }
    }
}

public object ListTidy {
    /** Fewer lists than this need no tidying. */
    public const val ENOUGH_LISTS: Int = 8
    public val QUIET_AFTER: Duration = Duration.ofDays(30)
    private const val FEWEST_QUIET = 3

    /** A list on Lists. */
    public data class Entry(
        val id: String,
        val name: String,
        val kind: ListFilter,
        val isShared: Boolean = false,
        val isPinned: Boolean = false,
    ) {
        public fun matches(filter: ListFilter): Boolean =
            when (filter) {
                ListFilter.ALL -> true
                ListFilter.SHARED -> isShared
                else -> kind == filter
            }
    }

    /** [list] as these rules see it. [showsProjects]: with V2 on a project is a kind of its own. */
    public fun entry(
        list: ClearList,
        showsProjects: Boolean,
    ): Entry {
        val kind =
            when {
                list.isTripNode -> ListFilter.TRIP
                list.isProject && showsProjects -> ListFilter.PROJECT
                else ->
                    when (list.listType) {
                        ListType.GROCERY -> ListFilter.GROCERY
                        ListType.TODO -> ListFilter.TODO
                        ListType.PACKING -> ListFilter.PACKING
                        ListType.GIFT -> ListFilter.GIFT
                        ListType.GENERAL -> ListFilter.OTHER
                    }
            }
        return Entry(list.id.toString(), list.name, kind, list.isSharedRemotely, list.isPinned)
    }

    /** Kept in sight however old: pinned, permanent, repeating, or with a day still to come. [all] finds a trip's stops. */
    public fun stays(
        list: ClearList,
        items: List<ListItem>,
        all: List<ClearList>,
        now: Instant,
        zone: ZoneId,
    ): Boolean {
        val today = now.atZone(zone).toLocalDate()
        val start = today.atStartOfDay(zone).toInstant()

        fun isToCome(date: Instant?) = date != null && date >= start
        return list.isPinned ||
            list.isPermanent ||
            list.recurrence != RecurrenceFrequency.OFF ||
            isToCome(list.eventDate) ||
            isToCome(list.eventEndDate) ||
            isToCome(list.reminderDate) ||
            (list.isTripNode && TripTree.tripDays(list.id, all, zone).lastOrNull().let { it != null && it >= today.toString() }) ||
            items.any { !it.isChecked && isToCome(it.dueDate) }
    }

    /** Empty when there is nothing to choose between. */
    public fun filters(lists: List<Entry>): List<ListFilter> {
        if (lists.size < ENOUGH_LISTS) return emptyList()
        val kinds = lists.map { it.kind }.toSet()
        val mixed = lists.map { it.isShared }.toSet().size > 1
        val offered = ListFilter.entries.filter { if (it == ListFilter.SHARED) mixed else kinds.size > 1 && it in kinds }
        return if (offered.isEmpty()) emptyList() else listOf(ListFilter.ALL) + offered
    }

    /** The lists not used for 30 days. [stays]: pinned, permanent, or with a day to come; asked only about old lists. */
    public fun <T> quiet(
        lists: List<T>,
        now: Instant,
        lastUsed: (T) -> Instant,
        stays: (T) -> Boolean,
    ): List<T> {
        if (lists.size < ENOUGH_LISTS) return emptyList()
        val quiet = lists.filter { Duration.between(lastUsed(it), now) >= QUIET_AFTER && !stays(it) }
        return if (quiet.size >= FEWEST_QUIET) quiet else emptyList()
    }

    // Folders

    public data class Folder(
        val id: String,
        val name: String,
        val isShared: Boolean = false,
    )

    public data class Suggestion(
        /** The folder there is; null: a new one. */
        val folder: String?,
        val name: String,
        val lists: List<String>,
        /** What "Not Now" remembers. */
        val keys: List<String>,
    )

    private const val FEWEST_SHARING_A_WORD = 3
    private const val FEWEST_OF_A_KIND = 4
    private const val SHORTEST_WORD = 3
    private val KINDS_WITH_A_FOLDER =
        listOf(ListFilter.GROCERY, ListFilter.PACKING, ListFilter.GIFT, ListFilter.TRIP, ListFilter.PROJECT)

    /** Words (`DestinationSuggest.words`) that say what sort of list it is, not what it is about. */
    private val GENERIC =
        DestinationSuggest.FILLER +
            (
                "shopping shop grocery todo task packing pack gift present idea trip project plan thing stuff item note weekly " +
                    "week daily day monthly month year today tomorrow old next last first other more extra big small best general misc random copy test"
            ).split(" ")

    public fun suggestion(
        lists: List<Entry>,
        folders: List<Folder>,
        dismissed: Set<String>,
    ): Suggestion? {
        val free = lists.filter { !it.isPinned }.map { it to DestinationSuggest.words(it.name).toSet() }
        val named =
            folders
                .map { it to DestinationSuggest.words(it.name).toSet() - DestinationSuggest.FILLER }
                .filter { it.second.isNotEmpty() }
        return intoFolder(free, named, dismissed)
            ?: if (lists.size < ENOUGH_LISTS) null else forWord(free, named, dismissed) ?: forKind(free, named, dismissed)
    }

    /** 1. A folder there is, whose name the list's name holds. */
    private fun intoFolder(
        free: List<Pair<Entry, Set<String>>>,
        named: List<Pair<Folder, Set<String>>>,
        dismissed: Set<String>,
    ): Suggestion? {
        val open =
            named
                .filter { !it.first.isShared }
                .sortedWith(
                    compareByDescending<Pair<Folder, Set<String>>> { it.second.size }.thenBy { it.first.name }.thenBy { it.first.id },
                )
        return free
            .mapNotNull { (list, words) ->
                val folder = open.firstOrNull { words.containsAll(it.second) }?.first ?: return@mapNotNull null
                (folder to list.id).takeIf { "into:${folder.id}:${list.id}" !in dismissed }
            }.groupBy({ it.first }, { it.second })
            .map { (folder, ids) -> Suggestion(folder.id, folder.name, ids, ids.map { "into:${folder.id}:$it" }) }
            .sortedWith(compareByDescending<Suggestion> { it.lists.size }.thenBy { it.name }.thenBy { it.folder })
            .firstOrNull()
    }

    private fun isNew(
        word: String,
        named: List<Pair<Folder, Set<String>>>,
    ): Boolean = named.none { it.second == setOf(word) }

    /** 2. A new one, for a word several names share. */
    private fun forWord(
        free: List<Pair<Entry, Set<String>>>,
        named: List<Pair<Folder, Set<String>>>,
        dismissed: Set<String>,
    ): Suggestion? {
        val (word, lists) =
            free
                .flatMap { (list, words) ->
                    words
                        .filter { it.length >= SHORTEST_WORD && it !in GENERIC && it.toIntOrNull() == null }
                        .map { it to list }
                }.groupBy({ it.first }, { it.second })
                .entries
                .filter { it.value.size >= FEWEST_SHARING_A_WORD && "word:${it.key}" !in dismissed && isNew(it.key, named) }
                .sortedWith(compareByDescending<Map.Entry<String, List<Entry>>> { it.value.size }.thenBy { it.key })
                .firstOrNull()
                ?.toPair() ?: return null
        return Suggestion(null, spelling(word, lists.first().name), lists.map { it.id }, listOf("word:$word"))
    }

    /** 3. A new one for a kind. */
    private fun forKind(
        free: List<Pair<Entry, Set<String>>>,
        named: List<Pair<Folder, Set<String>>>,
        dismissed: Set<String>,
    ): Suggestion? =
        KINDS_WITH_A_FOLDER
            .map { kind -> kind to free.filter { it.first.kind == kind }.map { it.first.id } }
            .filter { (kind, ids) ->
                ids.size >= FEWEST_OF_A_KIND &&
                    "kind:${kind.raw}" !in dismissed &&
                    DestinationSuggest.words(kind.title).all { isNew(it, named) }
            }
            // The first of the largest: kinds keep their order.
            .maxByOrNull { it.second.size }
            ?.let { (kind, ids) -> Suggestion(null, kind.title, ids, listOf("kind:${kind.raw}")) }

    /** [word] as it was typed in [name], with a capital. */
    private fun spelling(
        word: String,
        name: String,
    ): String {
        val typed = name.split(Regex("\\s+")).firstOrNull { word in DestinationSuggest.words(it) } ?: word
        return typed.trim { !it.isLetterOrDigit() }.replaceFirstChar { it.uppercase() }
    }
}

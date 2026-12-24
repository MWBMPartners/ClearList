package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import java.text.Collator
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Items still to get across the open lists, and how many lists (iOS `HomeView.openTotals`, the headers' count). */
public data class OpenTotals(
    val remaining: Int,
    val lists: Int,
)

/**
 * What the Lists screen shows (iOS `HomeView`, ViewsHomeView.swift): this account's lists, templates and
 * archive, less any waiting out a delete (iOS `isShown`), in iOS's order; the search sections; and each list's counts.
 */
public data class HomeContent(
    val sections: HomeListSections,
    /** Pinned then other lists, before any search (iOS `lists`). */
    val lists: List<ClearList>,
    /** Each shown list's and template's counts (rows show what's left; Soft shows checked of total). */
    val stats: Map<ListKey, ListStats>,
    /** Open items given to the user on each list (iOS `yoursCount`, "2 yours"). */
    val yours: Map<ListKey, Int>,
    val openTotals: OpenTotals,
    /** The archive button's count (iOS "Archive (n)"). */
    val archivedCount: Int,
    /** Where Buy Again and Compact's quick add put items: the first writable grocery list, else the first writable one. */
    val primaryWritableList: ClearList?,
    /**
     * The groups and the lists inside each (docs/groups/DESIGN.md §5.3 1): a section on Home that expands and collapses. Not while
     * searching, when the search shows lists flat. A list whose group isn't readable is an ordinary list in [sections].
     */
    val groups: List<GroupSection> = emptyList(),
) {
    /** Whether there is any list or template to show (the empty state, and New list in the tab bars). */
    val hasAnyLists: Boolean get() = sections.hasAnyLists

    /** Lists has nothing of its own to show because every list is in a folder (D47). */
    val allInFolders: Boolean get() = !hasAnyLists && groups.any { it.lists.isNotEmpty() }

    public fun stats(list: ClearList): ListStats = stats[list.key] ?: ListStats(emptyList(), list.budget)

    public fun yours(list: ClearList): Int = yours[list.key] ?: 0

    public companion object {
        public val EMPTY: HomeContent =
            HomeContent(
                HomeListSections(emptyList(), emptyList(), emptyList(), emptyList(), hasAnyLists = false),
                emptyList(),
                emptyMap(),
                emptyMap(),
                OpenTotals(0, 0),
                archivedCount = 0,
                primaryWritableList = null,
            )

        /**
         * Home for [scope]: [active] lists (neither archived nor templates), [templates] and [archived] as stored,
         * [items] by list, [hidden] the lists a delete is waiting on. Lists go pinned first, then most recently
         * updated (ties by id); templates by name as iOS sorts them ([LocalizedStandardOrder]). [myUserId] and
         * [myHouseholdName] (the household's "you") count the items given to the user.
         */
        public fun of(
            active: List<ClearList>,
            templates: List<ClearList>,
            archived: List<ClearList>,
            items: Map<ListKey, List<ListItem>>,
            scope: String,
            hidden: Set<UUID>,
            query: String,
            myUserId: String?,
            myHouseholdName: String?,
            locale: Locale = Locale.getDefault(),
        ): HomeContent {
            fun isShown(list: ClearList) = list.isVisible(scope) && list.id !in hidden
            // Everyday lists only: a stop never shows on Home, even one an older iPhone restored (ViewsHomeView.swift:18-26).
            // A list inside an archived group goes with it: it shows in the Archive under the group, not as an ordinary list (D16).
            val archivedGroups = ArchiveContent.archivedGroupIds(archived, scope, hidden)
            val folders = GroupLogic.folders((active + archived).filter(::isShown))
            val lists =
                ListDetail.inHomeOrder(
                    active.filter {
                        it.isEverydayList &&
                            !it.isTemplate &&
                            isShown(it) &&
                            GroupLogic.folderOf(it, folders) !in archivedGroups
                    },
                )
            // A list in a folder shows on the Folders tab, not here (D47); a search still finds it, and a folder root (it holds no
            // items, D4) is never a list row.
            val searching = query.isNotBlank()
            val split = GroupLogic.home(lists)
            val plain = if (searching) lists.filter { !it.isGroup } else split.ungrouped
            val groups = split.sections
            val pinned = plain.filter { it.isPinned }
            val regular = plain.filter { !it.isPinned }
            val names = LocalizedStandardOrder(locale)
            val shownTemplates =
                templates
                    .filter { it.isEverydayList && it.isTemplate && isShown(it) }
                    .sortedWith(compareBy<ClearList, String>(names) { it.name }.thenBy { it.id.toString().uppercase() })

            fun itemsOf(list: ClearList) = items[list.key].orEmpty()
            val priced = SameItem.withItemAmounts(items)
            val stats = (lists + shownTemplates).associate { it.key to ListStats(priced[it.key].orEmpty(), it.budget) }
            val yours = lists.associate { it.key to ListAssignments.openItemsForMe(it, itemsOf(it), myUserId, myHouseholdName) }
            val writable = lists.filter { !it.isSharedViewer }
            return HomeContent(
                sections = HomeListSections.of(pinned, regular, shownTemplates, query, ::itemsOf),
                lists = lists,
                stats = stats,
                yours = yours,
                openTotals = OpenTotals(SameItem.across(items, lists) { it.isOpen }.left, lists.count { !it.isGroup }),
                // Stops are filed in the archive by convention but never counted there (ViewsHomeView.swift:102-110).
                archivedCount = archived.count { it.isArchived && it.parentListId == null && isShown(it) },
                primaryWritableList =
                    writable.filter { !it.isGroup && !it.isProject }.let { open ->
                        open.firstOrNull { it.listType == ListType.GROCERY } ?: open.firstOrNull()
                    },
                groups = groups,
            )
        }
    }
}

/**
 * A list Home is asked to open by id (`clearlist.openListID`: widgets, links, joins, notifications; iOS
 * `HomeView.openRequestedList` and `requestedList`, ViewsHomeView.swift). It opens once the list is on
 * this device, which a join or a pull may still be bringing, so every change retries; a request that hasn't
 * resolved after [EXPIRY] is dropped.
 */
public object OpenListRequest {
    public val EXPIRY: Duration = 30.seconds

    /**
     * The active list [id] names for [scope]: not archived (a template counts) and visible to the account, or null.
     * Ids compare ignoring case: widgets write iOS's upper-case ids, joins lower case.
     */
    public fun resolve(
        id: String,
        lists: List<ClearList>,
        scope: String,
        /**
         * The stop [id] names, when it names one (Home's lists are the top level's): a shared trip's alert names the stop its plan or
         * bill is on, and that opens its trip, whose screen goes to the stop. A trip that is archived, or not a trip, opens nothing
         * (iOS `HomeView.requestedList`, ViewsHomeView.swift:1453-1459; seams review S1).
         */
        stop: ClearList? = null,
    ): ClearList? {
        val wanted = Ids.parse(id) ?: return null
        lists.firstOrNull { it.id == wanted && it.isEverydayList && it.isVisible(scope) }?.let { return it }
        if (stop == null || stop.id != wanted || !stop.isStop || !stop.isVisible(scope)) return null
        return lists.firstOrNull { it.id == stop.treeRootId && it.isEverydayList && it.isTripNode && it.isVisible(scope) }
    }
}

/**
 * Finder-like name order (Foundation `localizedStandardCompare`, which SwiftData uses to sort a `String` key path,
 * so iOS's templates query): the person's language, case ignored, accents counted, and runs of digits compared by
 * value ("List 2" before "List 10"). Names that still tie keep a fixed order.
 */
public class LocalizedStandardOrder(
    locale: Locale = Locale.getDefault(),
) : Comparator<String> {
    private val collator: Collator =
        Collator.getInstance(locale).apply {
            strength = Collator.SECONDARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }

    override fun compare(
        a: String,
        b: String,
    ): Int {
        val left = runs(a)
        val right = runs(b)
        for (index in 0 until minOf(left.size, right.size)) {
            val x = left[index]
            val y = right[index]
            val order = if (x.isNumber() && y.isNumber()) compareNumbers(x, y) else collator.compare(x, y)
            if (order != 0) return order
        }
        if (left.size != right.size) return left.size.compareTo(right.size)
        return a.compareTo(b)
    }

    private fun String.isNumber() = isNotEmpty() && first() in '0'..'9'

    /** Digits and everything else, in turn: "List 10a" is "List ", "10", "a". */
    private fun runs(text: String): List<String> {
        val runs = ArrayList<String>()
        var start = 0
        for (index in 1..text.length) {
            if (index == text.length || (text[index] in '0'..'9') != (text[start] in '0'..'9')) {
                runs += text.substring(start, index)
                start = index
            }
        }
        return runs
    }

    private fun compareNumbers(
        a: String,
        b: String,
    ): Int {
        val x = a.trimStart('0')
        val y = b.trimStart('0')
        return if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
    }
}

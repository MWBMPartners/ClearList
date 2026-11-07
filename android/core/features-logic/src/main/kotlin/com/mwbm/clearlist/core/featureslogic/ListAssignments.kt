package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/** A shared-list member as the people picker needs it (the `list_shares` row's fields). */
public data class ListMember(
    val userId: String,
    /** `owner`, `editor` or `viewer`. */
    val role: String,
    val displayName: String? = null,
)

/** How Share Out divides open items (iOS `ShareOutStrategy`). */
public enum class ShareOutStrategy {
    BY_CATEGORY,
    EVENLY,
    ;

    public fun displayName(listType: ListType): String =
        when (this) {
            BY_CATEGORY -> if (listType == ListType.GROCERY) "By Aisle" else "By Category"
            EVENLY -> "Evenly"
        }

    public fun description(listType: ListType): String =
        when (this) {
            BY_CATEGORY -> {
                val groups = if (listType == ListType.GROCERY) "aisles" else "categories"
                "Each person takes whole $groups, so nobody crosses the shop."
            }
            EVENLY -> "Items are dealt out one at a time, so everyone gets the same number."
        }
}

/** Someone just added to the people picker; [newMember] is the household row to save, null when an existing person was reused. */
public data class AddedPerson(
    val person: AssignablePerson,
    val newMember: HouseholdMember?,
)

/** How many of someone's items are done. */
public data class AssigneeProgress(
    val done: Int,
    val total: Int,
)

/** The people for one render of a list, looked up by key (iOS `AssignmentRoster`, `ViewsListDetailView.swift`). */
public class AssignmentRoster(
    public val people: List<AssignablePerson>,
    canEdit: Boolean,
    isShared: Boolean,
) {
    public val byKey: Map<String, AssignablePerson> = people.distinctBy { it.id }.associateBy { it.id }

    /** The user can give items out here (menus, Share Out). */
    public val offersAssigning: Boolean = canEdit

    /** Rows show the person button: a shared list, or someone besides the user. */
    public val showsControls: Boolean = canEdit && (isShared || people.any { !it.isMe })
}

/**
 * Who's getting what (iOS `ListAssignments`, `ServicesListAssignments.swift`).
 * Share Out divides the open items between people; Take Turns moves everyone's
 * items on by one person, like a chore rota.
 */
public object ListAssignments {
    /** The colour iOS gives the user on a personal list with no household yet. */
    public const val YOU_COLOR: String = "#5856D6"

    /**
     * Everyone [list]'s items can be given to, the current user first. A shared
     * list offers its members (owners first), then household people who aren't
     * members; a personal list, the household. Anyone an item still names (a
     * member not loaded yet, a name added on another device) is included too.
     */
    public fun people(
        list: ClearList,
        items: List<ListItem>,
        members: List<ListMember>,
        household: List<HouseholdMember>,
        myUserId: String?,
        myName: String?,
    ): List<AssignablePerson> {
        val people = mutableListOf<AssignablePerson>()
        val keys = mutableSetOf<String>()

        fun add(person: AssignablePerson) {
            if (keys.add(person.id)) people += person
        }

        fun memberName(member: ListMember): String = member.displayName?.trim()?.ifEmpty { null } ?: "Member"
        val me = myUserId?.lowercase()

        if (list.isSharedRemotely) {
            if (me != null) {
                val name = members.firstOrNull { it.userId.lowercase() == me }?.let(::memberName) ?: myName?.ifEmpty { null } ?: "Me"
                add(AssignablePerson(name, me, colorHex("u:$me"), isMe = true))
            }
            val owners = members.filter { it.role == "owner" }
            val others = members.filter { it.role != "owner" }.sortedBy { memberName(it).lowercase() }
            for (member in owners + others) {
                val id = member.userId.lowercase()
                add(AssignablePerson(memberName(member), id, colorHex("u:$id"), isMe = id == me))
            }
            val memberNames = people.map { it.name.lowercase() }.toSet()
            for (person in household) {
                if (person.isCurrentUser || person.name.lowercase() in memberNames) continue
                add(AssignablePerson(person.name, null, person.colorHex))
            }
        } else {
            for (person in household.filter { it.isCurrentUser } + household.filter { !it.isCurrentUser }) {
                add(AssignablePerson(person.name, null, person.colorHex, isMe = person.isCurrentUser))
            }
            if (people.none { it.isMe }) {
                val you = AssignablePerson("You", null, YOU_COLOR, isMe = true)
                people.add(0, you)
                keys += you.id
            }
        }

        for (item in ListDetail.uniqueById(items)) {
            val key = item.assigneeKey ?: continue
            if (key in keys) continue
            val userId = item.assignedToUserId?.lowercase()
            add(AssignablePerson(item.assignedTo?.ifEmpty { null } ?: "Someone", userId, colorHex(key), isMe = me != null && userId == me))
        }
        return people
    }

    /** A colour for someone without a household colour, the same on every device (and the same as iOS). */
    public fun colorHex(key: String): String {
        val palette = HouseholdMember.memberColors
        var hash = 0L
        key.codePoints().forEach { hash = (hash * 31 + it) and 0x7FFF_FFFF }
        return palette[(hash % palette.size).toInt()].hex
    }

    /**
     * Someone to add to the picker: an existing person of that name (ignoring
     * case) is reused; otherwise a new household member, in the first colour
     * nobody has yet. Null for a blank name.
     */
    public fun addPerson(
        rawName: String,
        people: List<AssignablePerson>,
        newId: () -> UUID = UUID::randomUUID,
    ): AddedPerson? {
        val name = ServerBounds.text(rawName.trim(), ServerBounds.DISPLAY_NAME_LENGTH)
        if (name.isEmpty()) return null
        people.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return AddedPerson(it, null) }
        val used = people.map { it.colorHex }.toSet()
        val color = HouseholdMember.memberColors.firstOrNull { it.hex !in used }?.hex ?: colorHex("n:" + name.lowercase())
        return AddedPerson(AssignablePerson(name, null, color), HouseholdMember(id = newId(), name = name, colorHex = color))
    }

    /**
     * How many open items ([ListItem.isOpen]: not checked, not crossed out) are the user's: by account on a shared list,
     * by household name on a personal one (ServicesListAssignments.swift:181-189).
     */
    public fun openItemsForMe(
        list: ClearList,
        items: List<ListItem>,
        myUserId: String?,
        myHouseholdName: String?,
    ): Int {
        val key =
            if (list.isSharedRemotely) {
                myUserId?.let { AssignablePerson.key(null, it) }
            } else {
                AssignablePerson.key(myHouseholdName ?: "You", null)
            } ?: return 0
        return ListDetail.uniqueById(items).count { it.isOpen && it.assigneeKey == key }
    }

    /** Whether rows offer assigning: always on a shared list, otherwise once there's someone besides the user. */
    public fun offersAssigning(
        list: ClearList,
        people: List<AssignablePerson>,
    ): Boolean = list.isSharedRemotely || people.any { !it.isMe }

    /** How many of the items given to [key] (null: to nobody) are done. Crossed-out items count in neither (ServicesListAssignments.swift:197-201). */
    public fun progress(
        key: String?,
        items: List<ListItem>,
    ): AssigneeProgress {
        val theirs = items.filter { it.assigneeKey == key && !it.isCrossedOut }
        return AssigneeProgress(theirs.count { it.isChecked }, theirs.size)
    }

    /**
     * Done/total per assignee key in one pass, so [leader] and [finished] don't rescan the items per person. Crossed-out
     * items count in neither (ServicesListAssignments.swift:203-209).
     */
    private fun progressByKey(items: List<ListItem>): Map<String, AssigneeProgress> =
        items
            .filter { !it.isCrossedOut }
            .mapNotNull { item ->
                item.assigneeKey?.let { it to item.isChecked }
            }.groupBy({ it.first }, { it.second })
            .mapValues { (_, checks) ->
                AssigneeProgress(checks.count { it }, checks.size)
            }

    /** Who has done most (a chores list's crown); nobody on a tie or before anything's done. */
    public fun leader(
        people: List<AssignablePerson>,
        items: List<ListItem>,
    ): AssignablePerson? {
        val byKey = progressByKey(items)
        val scores = people.map { it to (byKey[it.id]?.done ?: 0) }.sortedByDescending { it.second }
        val top = scores.firstOrNull() ?: return null
        if (top.second == 0 || scores.getOrNull(1)?.second == top.second) return null
        return top.first
    }

    /** The keys of people who have finished every item given to them (at least one). */
    public fun finished(
        people: List<AssignablePerson>,
        items: List<ListItem>,
    ): Set<String> {
        val byKey = progressByKey(items)
        return people.filter { person -> byKey[person.id]?.let { it.total > 0 && it.done == it.total } == true }.map { it.id }.toSet()
    }

    /**
     * Who gets each of [items]: whole aisles (in [aisleOrder]) or single items
     * in turn, always to whoever has least so far, counting [kept] items people
     * already have.
     */
    public fun shareOut(
        items: List<ListItem>,
        people: List<AssignablePerson>,
        kept: List<ListItem> = emptyList(),
        strategy: ShareOutStrategy,
        aisleOrder: List<AisleCategory>,
    ): Map<UUID, AssignablePerson> {
        if (people.isEmpty()) return emptyMap()
        val load = people.associate { it.id to 0 }.toMutableMap()
        for (item in kept) {
            val key = item.assigneeKey ?: continue
            load[key]?.let { load[key] = it + 1 }
        }

        val unique = ListDetail.uniqueById(items)
        val groups =
            when (strategy) {
                ShareOutStrategy.EVENLY -> unique.sortedBy { it.sortOrder }.map { listOf(it) }
                ShareOutStrategy.BY_CATEGORY -> {
                    val byCategory = unique.groupBy { it.category }
                    ListDetail.categories(aisleOrder, byCategory.keys).mapNotNull { category ->
                        byCategory[category]?.sortedBy { it.sortOrder }
                    }
                }
            }

        val result = LinkedHashMap<UUID, AssignablePerson>()
        for (group in groups) {
            val person = people.minBy { load[it.id] ?: 0 }
            group.forEach { result[it.id] = person }
            load[person.id] = (load[person.id] ?: 0) + group.size
        }
        return result
    }

    /**
     * A chore rota: each item moves to the next person (in [people] order, the
     * last back to the first) among those who have items. Null when fewer than
     * two people have any.
     */
    public fun takeTurns(
        items: List<ListItem>,
        people: List<AssignablePerson>,
    ): Map<UUID, AssignablePerson>? {
        val unique = ListDetail.uniqueById(items)
        val assignedKeys = unique.mapNotNull { it.assigneeKey }.toSet()
        val rota = people.filter { it.id in assignedKeys }
        if (rota.size < 2) return null
        val result = LinkedHashMap<UUID, AssignablePerson>()
        for (item in unique) {
            val key = item.assigneeKey ?: continue
            val index = rota.indexOfFirst { it.id == key }
            if (index < 0) continue
            result[item.id] = rota[(index + 1) % rota.size]
        }
        return result
    }
}

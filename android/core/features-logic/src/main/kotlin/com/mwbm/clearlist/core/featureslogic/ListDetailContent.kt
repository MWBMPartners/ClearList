package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Collaborator
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/**
 * What a list's screen shows (iOS `ListDetailView`, ViewsListDetailView.swift:182-249, 346-390, 733-815, 955-1067,
 * 1100-1187): the list's items in aisle sections in its store order, sorted as chosen, the Collected group, the
 * banners, which of the More menu's entries and bottom-bar controls it offers, and the people on it. A view-only
 * shared copy ([isReadOnly]) shows the same items and offers nothing that writes.
 */
public data class ListDetailContent(
    val list: ClearList,
    /** Each id once (iOS `ListViewSafety.uniqueByID`). */
    val items: List<ListItem>,
    val stats: ListStats,
    val sortOrder: ItemSortOrder,
    /** The person filter in force: the chosen one, unless the person it names has nothing left (iOS `activeFilter`). */
    val filter: PersonFilter,
    /** The open items the filter shows, by aisle. */
    val sections: List<ItemSection>,
    /** The collected items the filter shows, most recently collected first. */
    val collected: List<ListItem>,
    /** iOS `isReadOnlyShare`: a viewer's (or revoked) shared copy. */
    val isReadOnly: Boolean,
    /** The shared list's members as the header's avatars show them; empty for a personal list (iOS `shareParticipants`). */
    val participants: List<Collaborator>,
    /** Other members shopping this list right now (iOS `shoppersByList`). */
    val shoppers: List<String>,
    /** Everyone the list's items can be given to, the user first (iOS `people`). */
    val people: List<AssignablePerson>,
    val roster: AssignmentRoster,
    /**
     * Whether this person may clear ticked items: "Members can clear ticked items" for an editor of a shared list, always for an
     * admin (docs/groups/DESIGN.md D20). Open on a list that isn't shared; the server decides again.
     */
    val clearAllowed: Boolean = true,
) {
    /** Every collected item, whatever the filter: what Clear Collected removes and counts. */
    val collectedCount: Int get() = stats.checkedCount

    /** The other members' names, or null when the header names nobody (a personal list, members not loaded yet). */
    val otherNames: List<String>? get() = participants.takeIf { it.isNotEmpty() }?.filter { !it.isCurrentUser }?.map { it.name }

    /** "Your list is empty" instead of sections. */
    val isEmpty: Boolean get() = items.isEmpty()

    val showsTemplateBanner: Boolean get() = list.isTemplate

    /** The budget banner, when the list has a budget or any priced item. */
    val budgetBanner: BudgetBanner? get() = BudgetBanner.of(list, stats, isReadOnly)

    /** "Jo is shopping now". */
    val shoppingNowText: String? get() = shoppers.takeIf { it.isNotEmpty() }?.let(ListHeaderText::shoppingNow)

    /** The event card, when the list has an event date or a place. */
    val showsEventCard: Boolean get() = list.eventDate != null || !list.eventPlace.isNullOrEmpty()

    /**
     * More ▸ "Add Event Details…" (or "Event Details…" once [hasEventDetails]): on any list but a template that this user
     * can change (ViewsListDetailView.swift:1246-1257). A view-only copy's card still opens the sheet, to reply.
     */
    val offersEventDetails: Boolean get() = !isReadOnly && !list.isTemplate

    /**
     * More ▸ "Schedule & Reminders…" (with "On" under it once [hasSchedule]): on any list but a template that this user
     * can change, in the event's section (ViewsListDetailView.swift:1005-1012).
     */
    val offersSchedule: Boolean get() = !isReadOnly && !list.isTemplate

    /** The list recurs or reminds (iOS `hasSchedule`). */
    val hasSchedule: Boolean get() = ListSchedule.hasSchedule(list)

    /** The list has an event date or a place, even an empty one (iOS `list.eventDate != nil || list.eventPlace != nil`). */
    val hasEventDetails: Boolean get() = list.eventDate != null || list.eventPlace != null

    /** The card's "2 going · 1 maybe" on a shared list, from its event's [replies]; null on a personal list or before anyone's going. */
    public fun rsvpSummary(replies: Map<String, String>): String? = if (list.isSharedRemotely) EventText.rsvpSummary(replies) else null

    /** The people filter bar, once anything is given to someone. */
    val showsPeopleFilter: Boolean get() = items.any { it.assigneeKey != null }

    /** More ▸ "Clear Who's Getting What": once anything is someone's, for someone who can give items out. */
    val offersClearAssignments: Boolean get() = !isReadOnly && !list.isTemplate && showsPeopleFilter

    /**
     * More ▸ "Share Out Items…": on any list this user can give items out on but a template (ViewsListDetailView.swift:
     * 1018-1024); off ([sharesOut] false) while nothing is left to get.
     */
    val offersShareOut: Boolean get() = !isReadOnly && !list.isTemplate

    /** "Share Out Items…" is on: something is still to get (iOS `list.uncheckedCount > 0`). */
    val sharesOut: Boolean get() = stats.uncheckedCount > 0

    /**
     * More ▸ "Take Turns" (ViewsListDetailView.swift:1265-1269): everyone's items moved on to the next person, offered
     * once two or more people have items, where Share Out is; null otherwise.
     */
    val takeTurnsPlan: Map<UUID, AssignablePerson>? get() =
        if (offersShareOut) ListAssignments.takeTurns(items, people) else null

    /** The people filter bar's chips. */
    val peopleFilterChips: List<PeopleFilterChip> get() = PeopleFilterChip.of(people, items, isChores = list.listType == ListType.TODO)

    /** What replaces an empty filtered list, or null (ViewsListDetailView.swift `normalListContent`). */
    val filterEmpty: FilterEmpty? get() =
        when {
            sections.isNotEmpty() || collected.isNotEmpty() || filter == PersonFilter.Everyone -> null
            filter == PersonFilter.Nobody -> FilterEmpty.NOBODY
            else -> FilterEmpty.PERSON
        }

    /** "Start Shopping": an everyday grocery list this user can tick, with something still to get. */
    val offersStartShopping: Boolean get() =
        list.listType == ListType.GROCERY && !list.isTemplate && !isReadOnly && stats.uncheckedCount > 0

    /** The Collected group's red Clear: not for viewers, nor templates, whose ticked items are part of them. */
    val offersClearInCollected: Boolean get() = !isReadOnly && !list.isTemplate && clearAllowed

    /** More ▸ "Clear Collected (n)". */
    val offersClearCollected: Boolean get() = collectedCount > 0 && offersClearInCollected

    /** More ▸ "Reorder Items": by hand only while sorted by category, and only for someone who can edit. */
    val offersReorder: Boolean get() = sortOrder == ItemSortOrder.CATEGORY && !isReadOnly

    /** More ▸ "Set Budget…" / "Edit Budget…", and tapping the budget banner. */
    val offersBudget: Boolean get() = !isReadOnly

    /**
     * More ▸ "Scan Receipt…": on a grocery list this user can change (ViewsListDetailView.swift:1199-1211), whose items the
     * receipt then checks off (iOS `ReceiptScannerView(targetList:)`, :544-546). A grocery template offers it too, as
     * iOS checks only the list's type there.
     */
    val offersScanReceipt: Boolean get() = !isReadOnly && list.listType == ListType.GROCERY

    /** Ticking, swipe actions and adding. */
    val canEditItems: Boolean get() = !isReadOnly

    /** Ticking records purchases (grocery lists, not templates). */
    val recordsPurchases: Boolean get() = ListAdd.recordsPurchases(list)

    /** Whose [item] is, if anyone's. */
    public fun assignee(item: ListItem): AssignablePerson? = item.assigneeKey?.let { roster.byKey[it] }

    /** What a filtered list says when it has nothing (iOS strings at ViewsListDetailView.swift `normalListContent`). */
    public enum class FilterEmpty {
        /** "Everything is someone's." */
        NOBODY,

        /** "Nothing here yet. Items added now go to them." */
        PERSON,
    }

    public companion object {
        /**
         * The screen for [list] and its [items] as stored. Aisles follow a confident [learned] route for the list's
         * store, else the default order (lists have no manual layout on Android: STATUS M5b). [members] are the
         * shared list's members as the engine last loaded them, [household] the device's household, [myUserId] and
         * [myName] the signed-in user.
         */
        public fun of(
            list: ClearList,
            items: List<ListItem>,
            sortOrder: ItemSortOrder = ItemSortOrder.CATEGORY,
            filter: PersonFilter = PersonFilter.Everyone,
            learned: LearnedStoreLayout? = null,
            members: List<ListMember> = emptyList(),
            household: List<HouseholdMember> = emptyList(),
            myUserId: String? = null,
            myName: String? = null,
            shoppers: List<String> = emptyList(),
            /** [SameItem.linkedAmounts]: what a linked row adds to the budget. */
            amounts: Map<UUID, Double?> = emptyMap(),
        ): ListDetailContent {
            val unique = ListDetail.uniqueById(items)
            val active = PersonFilter.active(filter, unique)
            val aisleOrder = ShoppingItemOrdering.preferredOrder(null, learned)
            val isReadOnly = list.isSharedViewer
            val me = myUserId?.lowercase()
            val participants =
                members.map { member ->
                    Collaborator(
                        id = member.userId,
                        name = member.displayName ?: "Member",
                        isCurrentUser = me != null && member.userId.lowercase() == me,
                    )
                }
            val people = ListAssignments.people(list, unique, members, household, myUserId, myName)
            return ListDetailContent(
                list = list,
                items = unique,
                stats = ListStats(unique.map { if (it.id in amounts) it.copy(estimatedPrice = amounts[it.id]) else it }, list.budget),
                sortOrder = sortOrder,
                filter = active,
                sections = ListDetail.uncheckedSections(unique, active, aisleOrder, sortOrder),
                collected = ListDetail.collected(unique, active),
                isReadOnly = isReadOnly,
                participants = participants,
                shoppers = shoppers,
                people = people,
                roster = AssignmentRoster(people, canEdit = !isReadOnly && !list.isTemplate, isShared = list.isSharedRemotely),
            )
        }
    }
}

/** The budget banner's trailing edge (ViewsListDetailView.swift:724-744). */
public sealed interface BudgetTrailing {
    /** Spend has reached the budget: the "Over budget" capsule. */
    public data object OverBudget : BudgetTrailing

    /** The 60 × 5 bar, filled to [fill] (always finite, 0…1). */
    public data class Bar(
        val fill: Double,
    ) : BudgetTrailing

    /** No budget yet: a chevron inviting one. */
    public data object Chevron : BudgetTrailing

    /** A viewer's banner without a budget: nothing. */
    public data object None : BudgetTrailing
}

/**
 * The budget banner (iOS `ListDetailView.budgetBanner`, ViewsListDetailView.swift:685-756): the estimated spend, "of
 * {budget} budget" (or "Tap to set a budget", "estimated" for viewers), and on the right the bar, "Over budget" or a
 * chevron, in the status colour.
 */
public data class BudgetBanner(
    /** The priced items' total, or null when nothing has a price. */
    val spent: Double?,
    val budget: Double?,
    /** [ListStats.budgetStatusColor]: green, orange from 80 %, red from 100 %. */
    val statusColorHex: String,
    val trailing: BudgetTrailing,
    /** Viewers can't set a budget: the banner isn't a button and says "estimated". */
    val isReadOnly: Boolean,
) {
    /** With a budget the icon is filled and in the status colour, else the list's colour at 70 %. */
    val hasBudget: Boolean get() = budget != null

    public companion object {
        /** The banner for [list], or null when it has neither a budget nor a priced item. */
        public fun of(
            list: ClearList,
            stats: ListStats,
            isReadOnly: Boolean,
        ): BudgetBanner? {
            val spent = stats.estimatedTotal
            if (list.budget == null && spent == null) return null
            val ratio = stats.budgetUsageRatio
            val trailing =
                when {
                    ratio != null && ratio >= 1.0 -> BudgetTrailing.OverBudget
                    ratio != null -> BudgetTrailing.Bar(ListDetail.budgetDisplayRatio(ratio))
                    !isReadOnly -> BudgetTrailing.Chevron
                    else -> BudgetTrailing.None
                }
            return BudgetBanner(spent, list.budget, stats.budgetStatusColor, trailing, isReadOnly)
        }
    }
}

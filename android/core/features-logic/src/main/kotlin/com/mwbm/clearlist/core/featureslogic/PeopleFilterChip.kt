package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem

/**
 * One chip of the people filter bar (iOS `PeopleFilterBar`, ViewsListDetailView.swift:2577-2612): Everyone with what's
 * still open, each person who has items with how many of theirs are done, then Up for Grabs with what's open and
 * nobody's. Each picks its [filter].
 */
public sealed interface PeopleFilterChip {
    public val filter: PersonFilter

    /** "Everyone" with the open items. */
    public data class Everyone(
        val open: Int,
    ) : PeopleFilterChip {
        override val filter: PersonFilter get() = PersonFilter.Everyone
    }

    /**
     * A person with their done and total items. On a chores list ([isChores]) done jobs are stars ("⭐️1/2") and
     * whoever has done most wears the crown ([isLeader], "👑 Sam").
     */
    public data class Person(
        val person: AssignablePerson,
        val progress: AssigneeProgress,
        val isLeader: Boolean,
        val isChores: Boolean = false,
    ) : PeopleFilterChip {
        override val filter: PersonFilter get() = PersonFilter.Person(person.id)
    }

    /** "Up for Grabs" with the open items nobody has. */
    public data class UpForGrabs(
        val open: Int,
    ) : PeopleFilterChip {
        override val filter: PersonFilter get() = PersonFilter.Nobody
    }

    public companion object {
        /** The chips for [people] over a list's [items] (each once). */
        public fun of(
            people: List<AssignablePerson>,
            items: List<ListItem>,
            isChores: Boolean,
        ): List<PeopleFilterChip> {
            val withItems = people.filter { person -> items.any { it.assigneeKey == person.id } }
            // Open items only: crossed-out ones aren't still to get (design §7, People filter).
            val open = items.filter { it.isOpen }
            val upForGrabs = open.count { it.assigneeKey == null }
            val leader = if (isChores) ListAssignments.leader(withItems, items) else null
            return buildList {
                add(Everyone(open.size))
                withItems.forEach { person ->
                    add(Person(person, ListAssignments.progress(person.id, items), isLeader = person.id == leader?.id, isChores = isChores))
                }
                if (upForGrabs > 0) add(UpForGrabs(upForGrabs))
            }
        }
    }
}

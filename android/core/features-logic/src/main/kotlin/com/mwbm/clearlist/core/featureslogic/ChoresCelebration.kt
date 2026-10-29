package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType

/**
 * The chores list's cheer (iOS `collaborationModifiers`' `onChange`, ViewsListDetailView.swift:278-282): on a to-do
 * list, the moment someone has done every job given to them, "🌟 You finished all your jobs!" or "🌟 {name} finished
 * every job!", whoever ticked the last one (a collaborator's tick arriving counts too).
 */
public object ChoresCelebration {
    /** The keys of everyone who has done every job given to them (at least one); nobody on any list but a to-do list. */
    public fun finished(content: ListDetailContent): Set<String> =
        if (content.list.listType == ListType.TODO) ListAssignments.finished(content.people, content.items) else emptySet()

    /**
     * Whom to cheer as the finished keys go from [before] to [after]: the first of [people] (in their order) who has
     * just finished, or null when nobody has (iOS `people.first { new.subtracting(old).contains($0.id) }`).
     */
    public fun justFinished(
        before: Set<String>,
        after: Set<String>,
        people: List<AssignablePerson>,
    ): AssignablePerson? {
        val newly = after - before
        return people.firstOrNull { it.id in newly }
    }
}

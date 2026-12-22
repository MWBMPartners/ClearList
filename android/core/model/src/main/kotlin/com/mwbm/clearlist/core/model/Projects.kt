package com.mwbm.clearlist.core.model

import java.util.UUID

// A project is a list whose `layout` is "project"; its items are its tasks (ClearList V2, docs/clearlist-v2/ARCHITECTURE.md
// A5; wire: docs/API_CONTRACT.md §14; iOS ModelsProject.swift). Words are OWNER REVIEW.

public object ProjectLayout {
    public const val PROJECT: String = "project"

    /** Links one project holds (the server's `too_many`). */
    public const val MAX_LINKS: Int = 50
}

/** `project_type`. Null, or a value this build doesn't know, reads as general; an unknown one is kept. */
public enum class ProjectType(
    public val raw: String,
    public val title: String,
    public val emoji: String,
    /** Tasks offered one at a time; none is added until the person accepts it. */
    public val suggestedTasks: List<String>,
) {
    GENERAL("general", "General", "📋", emptyList()),
    TRIP("trip", "Trip", "🧳", emptyList()),
    DINNER_PARTY(
        "dinner_party",
        "Dinner party",
        "🍽️",
        listOf(
            "Invite guests",
            "Ask about diets and allergies",
            "Plan the menu",
            "Shop for food and drink",
            "Tidy up and set the table",
            "Cook",
        ),
    ),
    MEAL_PLAN(
        "meal_plan",
        "Meal plan",
        "🥘",
        listOf("Choose meals for the week", "Check what's in the cupboard", "Write the shopping list", "Shop", "Prepare ahead"),
    ),
    ;

    public companion object {
        public fun fromRaw(raw: String?): ProjectType = entries.firstOrNull { it.raw == raw } ?: GENERAL
    }
}

/** `project_links.role`. An unknown one reads as other. */
public enum class ProjectRole(
    public val raw: String,
) {
    MENU("menu"),
    SHOPPING("shopping"),
    PREPARATION("preparation"),
    RESPONSIBILITIES("responsibilities"),
    EXPENSES("expenses"),
    ITINERARY("itinerary"),
    OTHER("other"),
    ;

    public val title: String get() = raw.replaceFirstChar { it.uppercaseChar() }

    public companion object {
        public fun fromWire(wire: String?): ProjectRole = entries.firstOrNull { it.raw == wire } ?: OTHER
    }
}

/** A link a personal project keeps on the device until it is shared: ids only, never a name. */
public data class LocalProjectLink(
    val id: UUID = UUID.randomUUID(),
    val role: ProjectRole,
    val kind: Kind,
    val target: UUID,
) {
    public enum class Kind(
        public val raw: String,
    ) {
        LIST("list"),
        RECIPE("recipe"),
    }
}

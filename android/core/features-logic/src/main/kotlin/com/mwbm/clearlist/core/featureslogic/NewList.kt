package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.Locale

/** Templates turned into lists (iOS `ListTemplates`, ModelsList.swift:558-650). */
public object ListTemplates {
    /**
     * A new everyday list copied from [template] (iOS `startList(from:named:in:)`): named [name] trimmed of spaces
     * and line breaks, else the template's name; its emoji, type, colour and budget; and a copy of each of its
     * [items] in the template's order, every one unticked, who does what kept ([PermanentListCycle.copyOf]). The
     * template is left as it is. iOS also copies the store layout, which Android doesn't keep (M5b).
     */
    public fun startList(
        template: ClearList,
        items: List<ListItem>,
        name: String? = null,
        now: Instant = Instant.now(),
    ): Pair<ClearList, List<ListItem>> {
        val trimmed = name?.let(NewListForm::trimmed).orEmpty()
        val list =
            ClearList(
                name = trimmed.ifEmpty { template.name },
                emoji = template.emoji,
                listType = template.listType,
                accentColorHex = template.accentColorHex,
                budget = template.budget,
                purpose = template.purpose,
                createdAt = now,
                updatedAt = now,
            )
        return list to ListDetail.orderedItems(items).map { PermanentListCycle.copyOf(it, now = now) }
    }

    /**
     * A template copied from [list] (iOS `saveAsTemplate(_:in:)`, Home's and the list screen's "Save Copy as
     * Template"): its name, emoji, type, colour and budget, and a copy of each of its [items] in the list's order,
     * every one unticked, who does what kept. The list is left as it is.
     */
    public fun saveAsTemplate(
        list: ClearList,
        items: List<ListItem>,
        now: Instant = Instant.now(),
    ): Pair<ClearList, List<ListItem>> {
        val template =
            ClearList(
                name = list.name,
                emoji = list.emoji,
                listType = list.listType,
                accentColorHex = list.accentColorHex,
                isTemplate = true,
                budget = list.budget,
                purpose = list.purpose,
                createdAt = now,
                updatedAt = now,
            )
        return template to ListDetail.orderedItems(items).map { PermanentListCycle.copyOf(it, now = now) }
    }

    /**
     * "Move to Templates" (iOS `HomeView.markAsTemplate`): the list itself becomes a template, unpinned, no longer
     * permanent or complete, and every ticked item of [items] is unticked (returned are only the items that change).
     */
    public fun movedToTemplates(
        list: ClearList,
        items: List<ListItem>,
        now: Instant = Instant.now(),
    ): Pair<ClearList, List<ListItem>> {
        // Out of its folder too (D46): a template is never in one.
        val template =
            list.copy(
                isTemplate = true,
                isPinned = false,
                isPermanent = false,
                completedAt = null,
                groupId = null,
                folderId = null,
                rulesFollowGroup = true,
            )
        return template to items.filter { it.isChecked }.map { it.withChecked(false, by = null, at = now) }
    }

    /** "Move to Templates" is for the person's own lists: never a shared one, whose members would lose it (ViewsHomeView.swift:1284). */
    public fun canMoveToTemplates(list: ClearList): Boolean = !list.isSharedRemotely && !list.isTemplate && !list.isArchived
}

/**
 * What the New List sheet holds while it's open (iOS `NewListSheet`'s state, ViewsNewListSheet.swift:18-31): the
 * name, the kind (stored as the list's [emoji] and [type]), the colour, the budget as typed, and the template it
 * starts from. Each change returns the form after it, with iOS's rules: the kind follows the name ("Sam's wedding"
 * picks Wedding) until the person picks one or a template; the colour follows the kind until they pick a swatch, a
 * template, or Settings has a default accent.
 */
public data class NewListForm(
    val name: String,
    val emoji: String,
    val type: ListType,
    val colorHex: String,
    /** A kind (or a template) was picked: the name no longer changes it. */
    val kindManuallySet: Boolean = false,
    /** The colour came from the person (Settings' default accent, a swatch or a template): the kind no longer changes it. */
    val colorManuallySet: Boolean = false,
    val budgetText: String = "",
    /** The template chosen to start from, by the copy the sheet showed. */
    val template: ListKey? = null,
) {
    /** The kind the list's emoji stands for: the one the picker shows selected (none for a template's own emoji). */
    val kind: ListKind? get() = ListKind.matching(emoji)

    /** The icon on the name row's tile (iOS `ListIcon.symbol(for:type:)`). */
    val symbol: String get() = ListIcon.symbol(emoji, type)

    /** The name as it will be saved. */
    val trimmedName: String get() = trimmed(name)

    /** Create is offered once the name has more than spaces (iOS `canCreate`). */
    val canCreate: Boolean get() = trimmedName.isNotEmpty()

    /** The name field changed: the kind follows it until one is picked (iOS `onChange(of: name)` → `suggestKind`). */
    public fun typing(text: String): NewListForm {
        if (text == name) return this
        val typed = copy(name = text)
        if (kindManuallySet) return typed
        val suggested = ListKind.suggested(text) ?: return typed
        return if (suggested == ListKind.matching(emoji)) typed else typed.applying(suggested, manually = false)
    }

    /** A kind tapped in the picker: its icon and behaviour, and its colour unless one was chosen. */
    public fun picking(kind: ListKind): NewListForm = applying(kind, manually = true)

    /** A colour swatch tapped. */
    public fun pickingColor(hex: String): NewListForm = copy(colorHex = hex, colorManuallySet = true)

    /**
     * A template chip tapped (iOS `choose`): it copies the template's name, kind, colour and budget (to two decimals,
     * as iOS's `String(format: "%.2f")` writes it); tapping the chosen one again only deselects it, keeping what it
     * filled in.
     */
    public fun choosing(template: ClearList): NewListForm {
        if (this.template == template.key) return copy(template = null)
        return copy(
            template = template.key,
            name = template.name,
            type = template.listType,
            emoji = template.emoji,
            colorHex = template.accentColorHex,
            colorManuallySet = true,
            kindManuallySet = true,
            budgetText = template.budget?.let { CsvExport.printf(it, 2) }.orEmpty(),
        )
    }

    /** The chosen template has gone (sync deleted it): the button reads "Create List" again. */
    public fun withoutTemplate(): NewListForm = copy(template = null)

    public fun withBudgetText(text: String): NewListForm = copy(budgetText = text)

    /** The "✨ Suggested: £75" pill tapped: the field takes the amount to two decimals. */
    public fun usingSuggestedBudget(amount: Double): NewListForm = copy(budgetText = CsvExport.printf(amount, 2))

    /** The Trip kind with no template: Create makes a trip (iOS `makesTrip`), and a trip never shows a budget. */
    val makesTrip: Boolean get() = template == null && kind?.id == "trip"

    /**
     * The budget to save: what was typed, read as an amount; empty, unreadable or not above zero is none (iOS
     * `createList`). A trip has none: its budget field is hidden, so one typed before choosing Trip isn't saved.
     */
    public fun budget(locale: Locale = Locale.getDefault()): Double? =
        if (makesTrip) null else CurrencyFormat.parseInput(budgetText, locale)?.takeIf { it > 0 }

    /**
     * The list Create makes, or null while the name is blank: a fresh personal list of the chosen kind and colour,
     * or, from a template, [ListTemplates.startList] with [templateItems] and then the form's kind and colour; the
     * budget is the form's either way.
     */
    public fun newList(
        template: ClearList?,
        templateItems: List<ListItem>,
        now: Instant = Instant.now(),
        locale: Locale = Locale.getDefault(),
    ): Pair<ClearList, List<ListItem>>? {
        val trimmed = trimmedName.ifEmpty { return null }
        val (list, items) =
            if (template != null) {
                val (started, copies) = ListTemplates.startList(template, templateItems, trimmed, now)
                started.copy(emoji = emoji, listType = type, accentColorHex = colorHex) to copies
            } else {
                ClearList(name = trimmed, emoji = emoji, listType = type, accentColorHex = colorHex, createdAt = now, updatedAt = now) to
                    emptyList()
            }
        return list.copy(budget = budget(locale)) to items
    }

    private fun applying(
        kind: ListKind,
        manually: Boolean,
    ): NewListForm =
        copy(
            emoji = kind.emoji,
            type = kind.type,
            kindManuallySet = kindManuallySet || manually,
            colorHex = if (colorManuallySet) colorHex else kind.colorHex,
        )

    public companion object {
        /**
         * The sheet as it opens (iOS `NewListSheet.init`): the standard kind of Settings' Default List Type, in
         * Settings' Default Accent Color, else the kind's own colour ("" is Auto).
         */
        public fun start(
            defaultType: ListType,
            defaultAccentHex: String,
        ): NewListForm {
            val kind = ListKind.standard(defaultType)
            return NewListForm(
                name = "",
                emoji = kind.emoji,
                type = kind.type,
                colorHex = defaultAccentHex.ifEmpty { kind.colorHex },
                colorManuallySet = defaultAccentHex.isNotEmpty(),
            )
        }

        /**
         * The form for a list made to save something to (API_CONTRACT §22): grocery for shopping, else the kind its name
         * suggests, else general. Never a trip, which is an itinerary and not a list to keep things on.
         */
        public fun forSaving(
            name: String,
            grocery: Boolean,
            defaultAccentHex: String,
        ): NewListForm {
            val start = start(if (grocery) ListType.GROCERY else ListType.GENERAL, defaultAccentHex)
            return if (grocery || ListKind.suggested(name)?.id == "trip") start.copy(name = name) else start.typing(name)
        }

        /** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`: Unicode spaces and separators, tab, line breaks and NEL. */
        public fun trimmed(text: String): String = SwiftText.trimmed(text)
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.text.Normalizer
import java.util.Locale

/** The Lists screen's search matching (iOS `localizedCaseInsensitiveContains`). */
public object HomeSearch {
    /**
     * Whether [text] contains [query] ignoring case: "STRASSE" finds "Straße",
     * and composed and decomposed accents are the same letter. Accents still
     * count ("cafe" doesn't find "café"), as on iOS.
     */
    public fun matches(
        text: String,
        query: String,
    ): Boolean = folded(text).contains(folded(query))

    internal fun folded(text: String): String =
        Normalizer.normalize(text.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)
}

/** A list holding items that match a search when its name doesn't. */
public data class ItemMatch(
    val list: ClearList,
    val items: List<ListItem>,
) {
    /** The row shows up to three matching names, then "+N". */
    val shownItems: List<ListItem> get() = items.take(SHOWN)
    val moreText: String? get() = (items.size - SHOWN).takeIf { it > 0 }?.let { "+$it" }

    private companion object {
        const val SHOWN = 3
    }
}

/**
 * What the Lists screen shows for a search (iOS `HomeListSections`): lists and
 * templates whose name matches, then other lists holding matching items.
 */
public data class HomeListSections(
    val pinned: List<ClearList>,
    val regular: List<ClearList>,
    val templates: List<ClearList>,
    val itemMatches: List<ItemMatch>,
    /** Whether there is anything to show before searching. */
    val hasAnyLists: Boolean,
) {
    val isEmpty: Boolean get() = pinned.isEmpty() && regular.isEmpty() && templates.isEmpty() && itemMatches.isEmpty()

    public companion object {
        /** [items] gives a list's items. A query of only spaces and tabs shows everything. */
        public fun of(
            pinned: List<ClearList>,
            regular: List<ClearList>,
            templates: List<ClearList>,
            query: String,
            items: (ClearList) -> List<ListItem>,
        ): HomeListSections {
            val hasAnyLists = pinned.isNotEmpty() || regular.isNotEmpty() || templates.isNotEmpty()
            val trimmed = SwiftText.trimmedOfSpaces(query)
            if (trimmed.isEmpty()) return HomeListSections(pinned, regular, templates, emptyList(), hasAnyLists)

            // The query folded once, not once per list, template and item (HomeSearch.matches folds both sides).
            val foldedQuery = HomeSearch.folded(trimmed)

            fun matches(name: String) = HomeSearch.folded(name).contains(foldedQuery)
            val itemMatches =
                (pinned + regular).mapNotNull { list ->
                    if (matches(list.name)) return@mapNotNull null
                    items(list).filter { matches(it.name) }.takeIf { it.isNotEmpty() }?.let { ItemMatch(list, it) }
                }
            return HomeListSections(
                pinned.filter { matches(it.name) },
                regular.filter { matches(it.name) },
                templates.filter { matches(it.name) },
                itemMatches,
                hasAnyLists,
            )
        }

        /** "No results for …" replaces the lists while the search box isn't empty and nothing matched. */
        public fun showsNoResults(
            query: String,
            sections: HomeListSections,
        ): Boolean = query.isNotEmpty() && sections.isEmpty

        public fun noResultsTitle(query: String): String = "No results for \"$query\""
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import java.time.Instant

/**
 * Items from a link go into a list (iOS ContentView `handleAddItemsLink`, ContentView.swift:725-758):
 * `clearlist://addItems?listId=…&items=a,b,c&recipe=…` appends each name to that list when this account can see it
 * and edit it (archived lists and templates too, as iOS looks through every list), each with the person's own
 * emoji for the name and the catalog's aisle, placed after the list's last item, from the recipe when the link
 * names one. Nothing happens for a list that isn't here; the app doesn't open it. Recipe links go to [recipes]
 * ([RecipeLinkImports] in the app).
 *
 * Ids compare ignoring case (iOS compares its upper-case `uuidString` with the link's text, so only an upper-case
 * id works there; Android takes either).
 */
public class ListLinkImports(
    private val store: ListStore,
    private val repository: ListRepository,
    private val auth: AuthClient,
    private val emoji: RememberedEmoji,
    private val recipes: LinkedItemImports = LinkedItemImports.NOT_YET,
    private val clock: () -> Instant = Instant::now,
) : LinkedItemImports {
    override suspend fun addItems(link: DeepLink.AddItems) {
        val id = Ids.parse(link.listId) ?: return
        val scope = auth.accountScope
        // This account's shared copy first, then the personal list (iOS `fetchList`'s order).
        val list =
            store
                .copies(id)
                .sortedBy { if (it.isSharedRemotely) 0 else 1 }
                .firstOrNull { it.isVisible(scope) && !it.isSharedViewer } ?: return
        val remembered = emoji.remembered()
        val now = clock()
        // Sent like any edit, with no feed entry: iOS inserts them and only its save observer sends them.
        repository.addItems(list, announce = false) { _, items ->
            var sortOrder = ListDetail.nextSortOrder(items)
            link.items.map { name ->
                val (itemEmoji, category) = EmojiMemory.listItemStyle(name, remembered)
                ListItem(
                    name = name,
                    emoji = itemEmoji,
                    category = category,
                    recipeSource = link.recipe,
                    sortOrder = sortOrder++,
                    createdAt = now,
                )
            }
        }
    }

    override suspend fun importRecipe(link: DeepLink.Recipe): Unit = recipes.importRecipe(link)
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.featureslogic.RecipeReading
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.RecipePage
import com.mwbm.clearlist.core.network.RecipePageFetcher
import com.mwbm.clearlist.core.network.SharedRecipe
import com.mwbm.clearlist.core.network.SharedRecipeIngredient
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/** What Import Recipe's fetch came back with. */
public sealed interface RecipeFetch {
    public data class Found(
        val recipe: ParsedRecipe,
    ) : RecipeFetch

    /** [message] is what the sheet shows in red (iOS `RecipeImportError.errorDescription`). */
    public data class Failed(
        val message: String,
    ) : RecipeFetch
}

/** What V2's link import read. */
public sealed interface RecipeDocumentFetch {
    public data class Found(
        val document: RecipeDocument,
    ) : RecipeDocumentFetch

    public data class Failed(
        val message: String,
    ) : RecipeDocumentFetch
}

/**
 * Import Recipe from a web page (iOS `RecipeImportSheet` over `RecipeImportService`): the page fetched safely
 * ([pages], the app's [RecipePageFetcher]) and its Schema.org JSON-LD read; then the ingredients chosen go into the
 * list, with the recipe kept beside them. A page is read off the main thread.
 */
public class RecipeImports(
    private val pages: suspend (url: String) -> RecipePage,
    private val repository: ListRepository,
    private val emoji: RememberedEmoji,
    private val clock: () -> Instant = Instant::now,
    private val parsing: CoroutineContext = Dispatchers.Default,
) {
    public constructor(
        fetcher: RecipePageFetcher,
        repository: ListRepository,
        emoji: RememberedEmoji,
        clock: () -> Instant = Instant::now,
    ) : this(fetcher::fetch, repository, emoji, clock)

    /** "Import Recipe" for what was typed (iOS `fetchRecipe` and `importRecipe(from:)`). */
    public suspend fun fetch(typed: String): RecipeFetch {
        val url = RecipeImport.fetchUrl(typed)
        return when (val page = pages(url)) {
            RecipePage.InvalidUrl -> RecipeFetch.Failed(RecipeImport.NOT_VALID_URL)
            is RecipePage.FetchFailed -> {
                // People read the plain sentence; the request's own failure goes to the log (iOS `RecipeImportError.fetchFailed`).
                ErrorText.log("Recipe page not fetched: ${page.message}")
                RecipeFetch.Failed(RecipeImport.fetchFailed(ErrorText.CONNECTION))
            }
            RecipePage.TooLarge -> RecipeFetch.Failed(RecipeImport.PARSING_FAILED)
            is RecipePage.Html ->
                withContext(parsing) { RecipeImport.parsePage(page.html, url) }?.let { RecipeFetch.Found(it) }
                    ?: RecipeFetch.Failed(RecipeImport.NO_RECIPE_FOUND)
        }
    }

    /**
     * V2's import: the same fetch, guards and errors, read into the structured recipe (sections, author and stated diets
     * too). What the richer reader can't take falls back to V1's reading (iOS `importDocument(from:)`). Nothing is saved.
     */
    public suspend fun fetchDocument(typed: String): RecipeDocumentFetch {
        val url = RecipeImport.fetchUrl(typed)
        return when (val page = pages(url)) {
            RecipePage.InvalidUrl -> RecipeDocumentFetch.Failed(RecipeImport.NOT_VALID_URL)
            is RecipePage.FetchFailed -> {
                ErrorText.log("Recipe page not fetched: ${page.message}")
                RecipeDocumentFetch.Failed(RecipeImport.fetchFailed(ErrorText.CONNECTION))
            }
            RecipePage.TooLarge -> RecipeDocumentFetch.Failed(RecipeImport.PARSING_FAILED)
            is RecipePage.Html ->
                withContext(parsing) { readDocument(page.html, url) }?.let { RecipeDocumentFetch.Found(it) }
                    ?: RecipeDocumentFetch.Failed(RecipeImport.NO_RECIPE_FOUND)
        }
    }

    private fun readDocument(
        html: String,
        url: String,
    ): RecipeDocument? {
        val blocks = RecipeImport.extractJsonLd(html)
        RecipeReading.document(blocks, url)?.let { return it }
        val parsed = blocks.firstNotNullOfOrNull { RecipeImport.parseRecipeFromJsonLd(it, url) } ?: return null
        return RecipeDocument.from(
            RecipeDocument.Plain(
                title = parsed.name,
                sourceUrl = parsed.sourceUrl,
                imageUrl = parsed.imageUrl,
                servings = parsed.servings,
                prepTime = parsed.prepTime,
                cookTime = parsed.cookTime,
                ingredients = parsed.ingredients,
                instructions = parsed.instructions,
            ),
        )
    }

    /**
     * "Add n Items to {list}" (iOS `addIngredientsToList`): the [chosen] ingredients after the list's last item, sent
     * to a shared list's members as any add is, and the recipe kept with the list. Nothing on a view-only copy, a list
     * that has gone, or with nothing chosen; the items added come back.
     */
    public suspend fun add(
        list: ClearList,
        recipe: ParsedRecipe,
        chosen: Set<Int>,
    ): List<ListItem> {
        if (chosen.none { it in recipe.ingredients.indices }) return emptyList()
        val remembered = emoji.remembered()
        val now = clock()
        return repository.addRecipe(list, RecipeImport.saved(recipe, now)) { _, items ->
            RecipeImport.ingredientItems(recipe, chosen, ListDetail.nextSortOrder(items), remembered, now)
        }
    }
}

/** The shared recipes a `clearlist://recipe?code=…` link opens (`recipes`, `recipe_ingredients`, `recipe_imports`). */
public interface SharedRecipes {
    public suspend fun fetchRecipe(shareCode: String): SharedRecipe

    public suspend fun fetchIngredients(recipeId: String): List<SharedRecipeIngredient>

    /** Counts an import; best effort, signed in only. */
    public suspend fun recordImport(
        recipeId: String,
        listId: UUID,
    )
}

/** [SharedRecipes] on the Supabase calls iOS makes (ServicesSupabaseManager.swift:1319-1386). */
public class SupabaseSharedRecipes(
    private val rpc: SupabaseRpc,
    private val rest: SupabaseRest,
) : SharedRecipes {
    override suspend fun fetchRecipe(shareCode: String): SharedRecipe = rpc.fetchRecipe(shareCode)

    override suspend fun fetchIngredients(recipeId: String): List<SharedRecipeIngredient> = rpc.fetchIngredients(recipeId)

    override suspend fun recordImport(
        recipeId: String,
        listId: UUID,
    ): Unit = rest.recordRecipeImport(recipeId, listId)
}

/** "Couldn't Import Recipe" with its reason and OK (ContentView.swift:240-247, :634, :648). */
public data class RecipeLinkNotice(
    val message: String,
) {
    public companion object {
        public const val NO_LIST: String = "Create a list first, then open the recipe link again."
    }
}

/**
 * A shared recipe's link (iOS ContentView `handleRecipeLink`, ContentView.swift): the recipe and its
 * ingredients are read, the ingredients go into the primary writable list ([RecipeImport.primaryWritableList]) after
 * its last item, each with its amount (one "each" when the recipe gives none), the person's own emoji for its name
 * and the recipe's aisle (else the catalog's), "from" the recipe; that list opens, and the import is counted in
 * `recipe_imports`. Sent like any edit, with no feed entry, as iOS inserts them for its save observer to send. A
 * failure says why in "Couldn't Import Recipe"; an account change on the way drops the import quietly. Use from the
 * main thread.
 */
public class RecipeLinkImports(
    private val recipes: SharedRecipes,
    private val store: ListStore,
    private val repository: ListRepository,
    private val auth: AuthClient,
    private val settings: AppSettings,
    private val emoji: RememberedEmoji,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
) : LinkedItemImports {
    private val mutableNotice = MutableStateFlow<RecipeLinkNotice?>(null)

    /** The alert to show, until [dismissNotice]. */
    public val notice: StateFlow<RecipeLinkNotice?> get() = mutableNotice.asStateFlow()

    public fun dismissNotice() {
        mutableNotice.value = null
    }

    /** Items links are [ListLinkImports]'. */
    override suspend fun addItems(link: DeepLink.AddItems): Unit = Unit

    override suspend fun importRecipe(link: DeepLink.Recipe) {
        if (link.code.isEmpty()) return
        val lease = auth.accountLease
        scope.launch {
            try {
                auth.validate(lease)
                val recipe = recipes.fetchRecipe(link.code)
                auth.validate(lease)
                val ingredients = recipes.fetchIngredients(recipe.id)
                auth.validate(lease)
                val lists = ListDetail.inHomeOrder(store.activeLists(lease.scope).first())
                val list = RecipeImport.primaryWritableList(lists, settings[AppSetting.NATIVE_GROCERY_LIST_ID])
                if (list == null) {
                    mutableNotice.value = RecipeLinkNotice(RecipeLinkNotice.NO_LIST)
                    return@launch
                }
                val remembered = emoji.remembered()
                val now = clock()
                repository.addItems(list, announce = false) { _, items ->
                    var sortOrder = ListDetail.nextSortOrder(items)
                    ingredients.map { ingredient ->
                        val (itemEmoji, category) =
                            EmojiMemory.recipeItemStyle(ingredient.name, ingredient.normalizedName, ingredient.groceryCategory, remembered)
                        ListItem(
                            name = ingredient.name,
                            emoji = itemEmoji,
                            quantity = ingredient.quantity ?: 1.0,
                            unit = ingredient.unit ?: ItemUnit.EACH.raw,
                            category = category,
                            recipeSource = recipe.title,
                            sortOrder = sortOrder++,
                            createdAt = now,
                        )
                    }
                }
                // Home opens it (iOS writes the id for HomeView to observe).
                settings.set(AppSetting.OPEN_LIST_ID, list.id.toString())
                // Counting the import is best effort and needn't hold up the list.
                recipes.recordImport(recipe.id, list.id)
            } catch (_: CancellationException) {
                // The account changed: the import belonged to the old one. A real cancellation ends here.
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                if (auth.accountLease != lease) return@launch
                mutableNotice.value = RecipeLinkNotice(ErrorText.message(e))
            }
        }
    }
}

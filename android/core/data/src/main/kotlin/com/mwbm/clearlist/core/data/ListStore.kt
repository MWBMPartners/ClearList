package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID

/**
 * The lists and items the screens show and change (Room implements it in `:core:database`; iOS reads SwiftData
 * through `@Query` and edits the models in place). Reads are flows: the rows now, then again after every change.
 *
 * A list is one stored copy, named by its [ListKey]: its id and its account ([ClearList.sharedAccountScope], none
 * for a personal list). Writes reach exactly that copy, never another account's copy of the same shared list
 * (SYNC_SPEC §1.2). Screens write through [ListRepository], which tells the sync engine.
 */
public interface ListStore {
    /** Lists [scope] sees (iOS `isVisible(in:)`) that are neither archived nor templates (iOS Home's pinned and regular queries). */
    public fun activeLists(scope: String): Flow<List<ClearList>>

    /** Templates [scope] sees that aren't archived (iOS `HomeView.templateFilter`). */
    public fun templates(scope: String): Flow<List<ClearList>>

    /** Archived lists and templates [scope] sees (iOS Home's archive query). */
    public fun archivedLists(scope: String): Flow<List<ClearList>>

    /** The items of every list [scope] sees, by list. */
    public fun visibleItems(scope: String): Flow<Map<ListKey, List<ListItem>>>

    /** Of [visibleItems], the rows that show another item or are shown by one ([ListItem.sameItemId]). */
    public fun linkedItems(scope: String): Flow<Map<ListKey, List<ListItem>>>

    /**
     * The open items with a due date on the lists [scope] sees that are neither archived nor templates, each with its
     * list: what due reminders are armed for ([DueReminders]).
     */
    public fun dueItems(scope: String): Flow<List<Pair<ListItem, ClearList>>>

    /**
     * The lists [scope] sees that recur or remind and aren't archived, each with its items: what their reset and
     * completion-reminder notices are armed for ([ListReminders]) and which resets come due ([ListScheduleResets]).
     */
    public fun scheduledLists(scope: String): Flow<List<Pair<ClearList, List<ListItem>>>>

    /** The items with details on [scope]'s Home lists and the lists below them, each with its list: what date reminders read. */
    public fun datedItems(scope: String): Flow<List<Pair<ListItem, ClearList>>>

    /** A trip's lists as [scope] sees them, the root and every stop (iOS `@Query` of `id == rootID || rootListID == rootID`; M5 design §6.3). */
    public fun observeTree(
        rootId: UUID,
        scope: String,
    ): Flow<List<ClearList>>

    /** The plans of every list in that tree, by list id. */
    public fun observeTreeItems(
        rootId: UUID,
        scope: String,
    ): Flow<Map<UUID, List<ListItem>>>

    /**
     * Every live trip [scope] sees, each with its lists and plans: roots with `layout = itinerary`, not archived and not templates,
     * plus every list whose `rootListId` is one of them (stops are filed in the Archive by convention, so they are not filtered by
     * it). What Now and next reads (iOS `NowNextCollector.collect`'s fetch, ServicesNowNext.swift:84-90; [NowNextFeed]). A default,
     * so the stores the tests fake need not change.
     */
    public fun tripTrees(scope: String): Flow<List<TripTreeRows>> = flowOf(emptyList())

    /**
     * What Home reads meals from: the everyday lists [scope] sees, and their items that hold a meal or what a meal plan put
     * there. A default, so the stores the tests fake need not change.
     */
    public fun mealRows(scope: String): Flow<MealRows> = flowOf(MealRows())

    /** The household's "you" (iOS `householdMe`, the first current-user member): personal-list items are given to that name. */
    public fun householdMeName(): Flow<String?>

    /** Everyone in the household, oldest first (iOS `@Query(sort: \HouseholdMember.createdAt)`): who a list's items can go to. */
    public fun householdMembers(): Flow<List<HouseholdMember>>

    /** Adds someone to the household, or updates them by id (iOS `ListAssignments.addPerson` inserts a `HouseholdMember`). */
    public suspend fun saveHouseholdMember(member: HouseholdMember)

    /** The recipes saved on this device that [scope] can see, by name. */
    public fun recipes(scope: String): Flow<List<Recipe>> = flowOf(emptyList())

    /** The list each of those recipes is kept with, by recipe id; a recipe with no list isn't named. */
    public fun recipeListIds(scope: String): Flow<Map<UUID, UUID>> = flowOf(emptyMap())

    /**
     * The copy of list [id] that [scope] sees (iOS `isVisible(in:)`): the personal list, or that account's shared copy,
     * null while there is none. A list shared in place keeps its id and moves into the account's scope, so a screen
     * following it by id keeps showing it.
     */
    public fun observeList(
        id: UUID,
        scope: String,
    ): Flow<ClearList?>

    /** One copy's items, in their stored order. */
    public fun observeItems(key: ListKey): Flow<List<ListItem>>

    /** The items of one copy that have a photo (the row's camera badge), without loading any image. */
    public fun observeItemIdsWithPhotos(key: ListKey): Flow<Set<UUID>>

    /** One item's photo (Item Details; iOS `ListItem.photoData`), a JPEG, or null while it has none. */
    public fun observePhoto(
        key: ListKey,
        itemId: UUID,
    ): Flow<ByteArray?>

    public suspend fun list(key: ListKey): ClearList?

    /** Every stored copy of [id]: a personal list, and any account's shared copy. */
    public suspend fun copies(id: UUID): List<ClearList>

    public suspend fun items(key: ListKey): List<ListItem>

    /** Stores a new list with [items], in one transaction (a stored copy with the same key is replaced, its items kept). */
    public suspend fun insertList(
        list: ClearList,
        items: List<ListItem> = emptyList(),
    )

    /**
     * Settings ▸ Back Up Unassigned Personal Lists (iOS `AccountDataMigration.adoptUnassignedPersonalLists`): every
     * personal list no account backs up yet ("unassigned", or none) becomes [scope]'s, so its backup sends them. Shared
     * copies and lists another account backs up stay as they are. Returns how many changed.
     */
    public suspend fun adoptUnassignedPersonalLists(scope: String): Int

    /**
     * Several writes as one: all kept, or none when [block] throws. A default, so the stores the tests fake need not change.
     */
    public suspend fun <T> transaction(block: suspend () -> T): T = block()

    /**
     * Runs [change] on one copy's rows in a single write transaction, so nothing written meanwhile (a pull, another
     * screen) is lost between reading and writing. [change] gets the list as stored now. Null, with nothing
     * written, when that copy is gone.
     */
    public suspend fun <T> edit(
        key: ListKey,
        change: suspend ListRows.(list: ClearList) -> T,
    ): T?
}

/** One list copy's rows, inside [ListStore.edit]. */
public interface ListRows {
    public suspend fun items(): List<ListItem>

    public suspend fun item(id: UUID): ListItem?

    /** Saves the list, which must be the copy being edited (same id and account). */
    public suspend fun saveList(list: ClearList)

    /** Inserts or replaces an item of this copy. */
    public suspend fun saveItem(item: ListItem)

    public suspend fun deleteItem(id: UUID)

    /** Gives an item of this copy its photo, replacing any it had; nothing for an item that isn't here. */
    public suspend fun savePhoto(
        itemId: UUID,
        photo: ByteArray,
    )

    /** Removes an item's photo. */
    public suspend fun deletePhoto(itemId: UUID)

    /** Keeps a recipe imported into this copy, which goes when the copy does (iOS `recipeModel.list = list`). */
    public suspend fun saveRecipe(recipe: Recipe)

    /** Deletes this copy with its items. */
    public suspend fun deleteList()
}

/** The emoji the person chose per item name (iOS `RememberedEmoji`), by `EmojiMemory.key`. */
public fun interface RememberedEmoji {
    public suspend fun remembered(): Map<String, String>

    /**
     * The choices now, then again after each change (iOS `RememberedEmoji` is `@Observable`, so rows redraw as an
     * emoji is picked). A source that can't follow changes gives them once.
     */
    public fun observe(): Flow<Map<String, String>> = flow { emit(remembered()) }
}

/**
 * Choosing an item's emoji for its name (iOS `CustomEmojiService.saveMapping` / `removeMapping`): remembered on this
 * device by `EmojiMemory.key` and given to that name's new items from then on. Device-only, never synced.
 */
public interface CustomEmojiStore {
    /** Remembers [emoji] for [itemName]: the one mapping for that name updated, else a new one. Nothing for a blank name. */
    public suspend fun save(
        itemName: String,
        emoji: String,
    )

    /** Forgets every emoji chosen for [itemName]. */
    public suspend fun remove(itemName: String)
}

/** The everyday lists and their meal items, by list id ([ListStore.mealRows]). */
public data class MealRows(
    val lists: List<ClearList> = emptyList(),
    val items: Map<UUID, List<ListItem>> = emptyMap(),
)

/** One trip's lists (the root and every stop) and the plans of each, by list id ([ListStore.tripTrees]). */
public data class TripTreeRows(
    val lists: List<ClearList>,
    val items: Map<UUID, List<ListItem>>,
)

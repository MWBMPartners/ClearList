package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.designsystem.component.SheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.AddPanel
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.BoughtTogether
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID

/**
 * The lists the iOS style gallery seeds (ios/Clearlist/UtilitiesStyleGallery.swift), as the iOS reference captures in
 * docs/ios-reference/components show them: "Things to do with the LOML" (8 open items, one with a chosen 💍) and
 * "Groceries" (Milk to get; Sourdough, Bananas and Eggs collected, in that order). Plus a few more for the states
 * the gallery doesn't seed: more aisles, a budget, a view-only shared copy.
 */
object Gallery {
    val NOW: Instant = Instant.parse("2026-10-28T09:41:00Z")

    /** Where the iOS captures were taken: due dates read in London. */
    val ZONE: java.time.ZoneId = java.time.ZoneId.of("Europe/London")

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    /** Items are numbered in the order the gallery adds them; each was added a minute after the one before. */
    private fun items(
        minutesAgo: Long,
        vararg rows: Pair<String, AisleCategory>,
        checked: Set<String> = emptySet(),
        emoji: Map<String, String> = emptyMap(),
        firstId: Int,
    ): List<ListItem> =
        rows.mapIndexed { index, (name, category) ->
            val created = NOW.minusSeconds((minutesAgo + rows.size - index) * 60)
            ListItem(
                id = id(firstId + index),
                name = name,
                emoji = emoji[name].orEmpty(),
                category = category,
                sortOrder = index,
                isChecked = name in checked,
                // Ticked one after the other as the gallery seeds them.
                checkedAt = if (name in checked) NOW.minusSeconds(60L - index) else null,
                createdAt = created,
            )
        }

    val groceries =
        ClearList(
            id = id(1),
            name = "Groceries",
            listType = ListType.GROCERY,
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(51 * 60),
        )

    /**
     * tools/ios_gallery_shake.patch's purchase history: coffee bought on each of the last five days, yoghurt four,
     * pasta three, apples two, all checked off Groceries.
     */
    val shakeHistory: List<PurchaseRecord> =
        listOf("coffee" to 5, "yoghurt" to 4, "pasta" to 3, "apples" to 2).flatMap { (name, times) ->
            List(times) { n -> PurchaseRecord.create(name, 1.0, "each", NOW.minusSeconds((n + 1) * 86_400L), listName = "Groceries") }
        }

    val groceryItems: List<ListItem> =
        items(
            51,
            "Milk" to AisleCategory.DAIRY,
            "Sourdough" to AisleCategory.BAKERY,
            "Bananas" to AisleCategory.PRODUCE,
            "Eggs" to AisleCategory.DAIRY,
            checked = setOf("Sourdough", "Bananas", "Eggs"),
            firstId = 10,
        )

    val loml =
        ClearList(
            id = id(2),
            name = "Things to do with the LOML",
            listType = ListType.TODO,
            emoji = "❤️",
            accentColorHex = "#FF2D55",
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(47 * 60),
        )
    val lomlItems: List<ListItem> =
        items(
            47,
            "The play that goes wrong" to AisleCategory.OTHER,
            "South African restaurant" to AisleCategory.OTHER,
            "Thailand" to AisleCategory.OTHER,
            "Titanique" to AisleCategory.OTHER,
            "Get engaged" to AisleCategory.OTHER,
            "Picnic in the park" to AisleCategory.OTHER,
            "Wine tasting" to AisleCategory.OTHER,
            "Cinema night" to AisleCategory.OTHER,
            emoji = mapOf("Get engaged" to "💍"),
            firstId = 20,
        )

    /**
     * tools/ios_gallery_due.patch's LOML list (`-ClearlistGallery due`): "The play that goes wrong" due tomorrow at 9,
     * "South African restaurant" due at 8 this morning (overdue), "Thailand" with a note, and "Titanique" due tonight at
     * 19:30 with a note.
     */
    val dueLomlItems: List<ListItem> =
        lomlItems.map { item ->
            when (item.name) {
                "The play that goes wrong" -> item.copy(dueDate = Instant.parse("2026-10-29T09:00:00Z"))
                "South African restaurant" -> item.copy(dueDate = Instant.parse("2026-10-28T08:00:00Z"))
                "Thailand" -> item.copy(notes = "Two weeks in March")
                "Titanique" -> item.copy(dueDate = Instant.parse("2026-10-28T19:30:00Z"), notes = "Front row")
                else -> item
            }
        }

    /** The gallery saves 💍 for "Get engaged" (`CustomEmojiService.saveMapping`), so that one shows. */
    val remembered: Map<String, String> = mapOf("get engaged" to "💍")

    /** A bigger shop across five aisles, two collected, with amounts. */
    val bigShopItems: List<ListItem> =
        items(
            30,
            "Bananas" to AisleCategory.PRODUCE,
            "Spinach" to AisleCategory.PRODUCE,
            "Sourdough" to AisleCategory.BAKERY,
            "Chicken thighs" to AisleCategory.MEAT_SEAFOOD,
            "Milk" to AisleCategory.DAIRY,
            "Greek yogurt" to AisleCategory.DAIRY,
            "Frozen peas" to AisleCategory.FROZEN,
            "Olive oil" to AisleCategory.CANNED_PANTRY,
            "Eggs" to AisleCategory.DAIRY,
            checked = setOf("Spinach", "Eggs"),
            firstId = 40,
        ).map {
            when (it.name) {
                "Milk" -> it.copy(quantity = 2.0, unit = "L")
                "Chicken thighs" -> it.copy(quantity = 500.0, unit = "g")
                "Bananas" -> it.copy(quantity = 6.0)
                else -> it
            }
        }

    /** Prices for the budget banner: £33.40 of a £40 budget (orange, past 80%). */
    val pricedItems: List<ListItem> =
        groceryItems.map {
            it.copy(
                estimatedPrice =
                    when (it.name) {
                        "Milk" -> 1.65
                        "Sourdough" -> 3.95
                        "Bananas" -> 1.20
                        else -> 26.60
                    },
            )
        }

    const val ME = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** The LOML list shared with this user as a viewer by Aleesha, who added its items. */
    val viewerCopy: ClearList =
        loml.copy(isSharedRemotely = true, sharedAccountScope = ME, shareRole = ShareRole.VIEWER, shareOwnerId = "aleesha")
    val viewerMembers =
        listOf(
            ListMember("aleesha", "owner", "Aleesha"),
            ListMember(ME, "viewer", "Xavi"),
        )
    val viewerItems: List<ListItem> = lomlItems.take(4).map { it.copy(addedBy = "Aleesha") }

    /** The LOML list's items as Aleesha's copy has them, every one added by her (ios_gallery_members.patch). */
    val sharedLomlItems: List<ListItem> = lomlItems.map { it.copy(addedBy = "Aleesha") }

    /**
     * The same copy once access ended (iOS `handleRevocation`): read-only, its members forgotten. As the iOS gallery
     * shows it, restored from the Archive; the screen draws an archived one the same.
     */
    val revokedCopy: ClearList = viewerCopy.copy(shareRole = ShareRole.REVOKED)

    /**
     * tools/ios_gallery_event.patch's event on the LOML list (`-ClearlistGallery event-card|event-details`): Sunday 1
     * November at 19:00 at "Southbank Centre, London" (iOS seeds it three days from the capture, which was then).
     */
    val EVENT: Instant = Instant.parse("2026-11-01T19:00:00Z")
    val eventLoml: ClearList = loml.copy(eventDate = EVENT, eventPlace = "Southbank Centre, London")

    /** The patch's Aleesha, Sam and Jo, with the ids it gives them, so their avatars take iOS's colours. */
    const val SAM = "5b2e8c1d-7f3a-4e9b-8c6d-1a2b3c4d5e6f"
    const val JO = "9c4d2e1f-3b5a-4c7d-9e8f-0a1b2c3d4e5f"

    /**
     * The same list as the editor's copy Aleesha shared, with Sam and Jo on it too (`event-shared`, `event-rsvp`):
     * Aleesha and the user going, Sam maybe, Jo not replied.
     */
    val eventShared: ClearList =
        eventLoml.copy(isSharedRemotely = true, sharedAccountScope = ME, shareRole = ShareRole.EDITOR, shareOwnerId = "aleesha")
    val eventMembers =
        listOf(
            ListMember("aleesha", "owner", "Aleesha"),
            ListMember(SAM, "editor", "Sam"),
            ListMember(JO, "editor", "Jo"),
            ListMember(ME, "editor", "Xavi"),
        )
    val eventReplies: Map<String, String> = mapOf("aleesha" to "going", ME to "going", SAM to "maybe")

    /** The same list as an editor's copy (the members gallery's `activity` and `muted` screens). */
    val editorCopy: ClearList = viewerCopy.copy(shareRole = ShareRole.EDITOR)
    val editorMembers =
        listOf(
            ListMember("aleesha", "owner", "Aleesha"),
            ListMember(ME, "editor", "Xavi"),
        )

    /**
     * The gallery's "Example" list given out in a household of Sam and Jo (tools/ios_gallery_assign.patch): "Book the
     * hall" is yours, "Order the cake" Sam's, "Send invites" Jo's and collected, "Balloons" nobody's.
     */
    val example =
        ClearList(
            id = id(3),
            name = "Example",
            listType = ListType.GENERAL,
            emoji = "💼",
            accentColorHex = "#007AFF",
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(60L * 24 * 180 * 60),
        )
    val sam = HouseholdMember(id = id(60), name = "Sam", colorHex = "#FF6B6B", createdAt = NOW.minusSeconds(120))
    val jo = HouseholdMember(id = id(61), name = "Jo", colorHex = "#2DD4BF", createdAt = NOW.minusSeconds(60))
    val household: List<HouseholdMember> = listOf(sam, jo)
    val exampleItems: List<ListItem> =
        items(
            60L * 24 * 180,
            "Book the hall" to AisleCategory.OTHER,
            "Order the cake" to AisleCategory.BAKERY,
            "Send invites" to AisleCategory.OTHER,
            "Balloons" to AisleCategory.OTHER,
            checked = setOf("Send invites"),
            firstId = 70,
        ).map {
            when (it.name) {
                "Book the hall" -> it.copy(assignedTo = "You")
                "Order the cake" -> it.copy(assignedTo = "Sam")
                "Send invites" -> it.copy(assignedTo = "Jo")
                else -> it
            }
        }

    /**
     * The same list after More ▸ Take Turns (tools/ios_gallery_shareout.patch `taketurns`): everyone's items moved on
     * to the next person, so "Book the hall" is Sam's, "Order the cake" Jo's and the collected "Send invites" yours.
     */
    val exampleTakenTurns: List<ListItem> =
        exampleItems.map {
            when (it.name) {
                "Book the hall" -> it.copy(assignedTo = "Sam")
                "Order the cake" -> it.copy(assignedTo = "Jo")
                "Send invites" -> it.copy(assignedTo = "You")
                else -> it
            }
        }

    /** The same list as a to-do list (tools/ios_gallery_shareout.patch's chores screens). */
    val exampleChores: ClearList = example.copy(listType = ListType.TODO)

    /** The chores list just after [name] was ticked, at the gallery's time. */
    fun exampleTicked(name: String): List<ListItem> =
        exampleItems.map {
            if (it.name ==
                name
            ) {
                it.copy(isChecked = true, checkedAt = NOW)
            } else {
                it
            }
        }

    /** The iOS references were captured in October: its seasonal chips (Pumpkin, Sweets, Toffee Apples). */
    const val MONTH: Int = 10

    /** The add panel for [list] and [items] with nothing learned or bought yet, as the iOS gallery has it. */
    fun panel(
        list: ClearList,
        items: List<ListItem>,
    ): AddPanelState =
        AddPanelState(
            chips = AddPanel.visibleChips(AddPanel.chipPool(list.listType, items, emptyList(), emptyList(), MONTH), items, emptySet()),
            moreSections = SuggestionBank.allItems(list.listType, month = MONTH),
        )

    /** Groceries with "Bana" typed: autocomplete, the usual six, and two receipt names. */
    fun typingPanel(): AddPanelState =
        panel(groceries, groceryItems).copy(
            suggestions = ItemCatalog.suggestions("Bana"),
            quantitySuggestion = AmountDefault(6.0, "each"),
            receiptVariants = listOf("Bananas Loose", "Fairtrade Bananas 5pk"),
        )

    /** Groceries just after Pasta was added: what's often bought with it. */
    fun boughtTogetherPanel(): AddPanelState =
        panel(groceries, groceryItems).copy(
            boughtTogether =
                AddPanel.BoughtTogetherOffer(
                    "Pasta",
                    listOf("Parmesan", "Basil", "Passata").map { BoughtTogether.Suggestion(it, it.lowercase(), "", 3, 0.75) },
                ),
        )

    /** What a paste of a recipe's shopping brought to Bulk Add. */
    val pasted: List<String> = listOf("chopped tomatoes", "Basil", "mozzarella", "Garlic bread")

    /** tools/ios_gallery_recipe.patch's recipe: Pesto pasta as if just read from its page. */
    val pesto: ParsedRecipe =
        ParsedRecipe(
            name = "Pesto pasta",
            imageUrl = null,
            servings = "4",
            prepTime = "10m",
            cookTime = "15m",
            ingredients =
                listOf(
                    "400g spaghetti",
                    "2 garlic cloves",
                    "50g pine nuts",
                    "1 large bunch of basil",
                    "50g Parmesan, finely grated",
                    "100ml olive oil",
                ),
            instructions = emptyList(),
            sourceUrl = "https://example.com/pesto-pasta",
        )

    /**
     * `recipe-rows`: Groceries after Import Recipe added three of Pesto pasta's ingredients (the first, third and
     * fourth), as the sheet makes them, after the list's last item.
     */
    val recipeGroceryItems: List<ListItem> =
        groceryItems +
            RecipeImport
                .ingredientItems(pesto, setOf(0, 2, 3), nextSortOrder = groceryItems.size, remembered = emptyMap(), now = NOW)
                .mapIndexed { index, item -> item.copy(id = id(70 + index)) }

    /** The screen's state for [list] and [items], as the view model builds it. */
    fun state(
        list: ClearList,
        items: List<ListItem>,
        expanded: Boolean = false,
        sortOrder: ItemSortOrder = ItemSortOrder.CATEGORY,
        members: List<ListMember> = emptyList(),
        reordering: Boolean = false,
        shoppers: List<String> = emptyList(),
        pendingDelete: ListItem? = null,
        household: List<HouseholdMember> = emptyList(),
        filter: PersonFilter = PersonFilter.Everyone,
    ): ListDetailState =
        ListDetailState(
            pendingDelete = pendingDelete,
            loaded = true,
            content =
                ListDetailContent.of(
                    list,
                    items,
                    sortOrder,
                    filter,
                    members = members,
                    household = household,
                    myUserId =
                        ME.takeIf {
                            members.isNotEmpty()
                        },
                    shoppers = shoppers,
                ),
            isGone = false,
            isCollectedExpanded = expanded,
            isReordering = reordering,
            recentlyChanged = emptySet(),
            itemIdsWithPhotos = emptySet(),
            currencyCode = "GBP",
            rememberedEmoji = remembered,
            // Signed in, as the iOS captures are: the Where section offers Find on Map.
            canFindPlace = true,
        )
}

/**
 * The iPhone 17 Pro's status bar (62 pt) above the screen, so the captures line up with the iOS references
 * (Robolectric draws no system bars).
 */
@Composable
fun PhoneFrame(
    list: ClearList,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(screenBackground(list))) {
        Spacer(Modifier.fillMaxWidth().height(62.dp))
        content()
    }
}

/**
 * The add panel's sheets as the screenshots draw them: in a popup over the whole window (as the app's sheet window
 * covers the status bar), under [PhoneFrame]'s 62 dp band, slid up to their detent.
 */
internal val PopupSheetWindow: SheetWindow =
    SheetWindow { state, onDismiss, showsGrabber, containerColor, content ->
        Popup(WindowOrigin, properties = PopupProperties(focusable = false, clippingEnabled = false)) {
            Box(Modifier.fillMaxSize()) { inPlaceSheetWindow(62.dp).Show(state, onDismiss, showsGrabber, containerColor, content) }
        }
    }

/** A popup at the window's top left, whatever it's anchored to. */
private object WindowOrigin : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}

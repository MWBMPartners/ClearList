package com.mwbm.clearlist.feature.listdetail

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.featureslogic.ItemSortOrder
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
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

    /** The screen's state for [list] and [items], as the view model builds it. */
    fun state(
        list: ClearList,
        items: List<ListItem>,
        expanded: Boolean = false,
        sortOrder: ItemSortOrder = ItemSortOrder.CATEGORY,
        members: List<ListMember> = emptyList(),
        reordering: Boolean = false,
        shoppers: List<String> = emptyList(),
    ): ListDetailState =
        ListDetailState(
            loaded = true,
            content =
                ListDetailContent.of(
                    list,
                    items,
                    sortOrder,
                    members = members,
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
 * Shows [content] and makes sure its window has drawn it (core/designsystem's `setContentForCapture`): Robolectric
 * sometimes leaves a Compose window that opens after another in the same run undrawn, so the view is invalidated and
 * the main looper idled before anything is captured.
 */
fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

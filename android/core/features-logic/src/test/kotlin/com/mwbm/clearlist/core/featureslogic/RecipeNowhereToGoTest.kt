package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlin.test.Test
import kotlin.test.assertNull

/** iOS `DeepLinkAddItemsTests.recipeWithNoWritableListHasNowhereToGo` (CompanionInboxTests.swift:516): a recipe has no list to go to. */
class RecipeNowhereToGoTest {
    @Test
    fun recipeWithNoWritableListHasNowhereToGo() {
        val viewer =
            ClearList(
                name = "Shared",
                listType = ListType.GROCERY,
                isSharedRemotely = true,
                sharedAccountScope = "alice",
                shareRole = ShareRole.VIEWER,
            )
        assertNull(RecipeImport.primaryWritableList(listOf(viewer), ""))
    }
}

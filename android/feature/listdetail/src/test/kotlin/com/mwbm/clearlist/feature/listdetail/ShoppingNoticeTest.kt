package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.model.ClearList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Security review 2, F5 (iOS `ShoppingSheet.sharedNotice`). */
class ShoppingNoticeTest {
    private val shared = ClearList(name = "Flat shop", isSharedRemotely = true)

    @Test
    fun `a shared list says others will see the changes, and the recipe's name when one goes with them`() {
        assertNull(sharedNotice(ShoppingUi(target = ClearList(name = "Mine"), fromRecipe = true)))
        assertEquals(R.string.shop_others_see_recipe, sharedNotice(ShoppingUi(target = shared, fromRecipe = true)))
        assertEquals(R.string.shop_others_see, sharedNotice(ShoppingUi(target = shared)))
    }
}

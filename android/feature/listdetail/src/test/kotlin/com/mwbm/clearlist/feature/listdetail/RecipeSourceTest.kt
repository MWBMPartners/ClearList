package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** iOS `RecipePageTests`: a recipe's link says where it really goes, whatever its author called the site. */
class RecipeSourceTest {
    @Test
    fun `a link is named by its real host`() {
        assertEquals("evil.example", recipeSourceHost("https://evil.example/cake"))
        assertNull(recipeSourceHost("https://bbcgoodfood.com@evil.example/cake"))
        assertNull(recipeSourceHost("ftp://evil.example/cake"))
        assertNull(recipeSourceHost(null))
    }
}

package com.mwbm.clearlist.core.catalog

import kotlin.test.Test
import kotlin.test.assertEquals

/** Swift's Characters: user-perceived characters, the same on the JDK and on ART (`:compat:device`). */
class GraphemesTest {
    @Test
    fun `a string's characters keep emoji, keycaps and marks whole`() {
        assertEquals(listOf("a", "👨‍👩‍👧", "b"), "a👨‍👩‍👧b".graphemes())
        assertEquals(listOf("*️⃣", " ", "x"), "*️⃣ x".graphemes())
        assertEquals(listOf("é", "c", "l"), "écl".graphemes())
        assertEquals(listOf("-́", "x"), "-́x".graphemes())
        assertEquals(listOf("𝐀", "1"), "𝐀1".graphemes())
        assertEquals(emptyList(), "".graphemes())
    }

    @Test
    fun `the first characters, the count and the characters agree`() {
        val text = "🍎 éclair"
        assertEquals(text.graphemes().size, text.graphemeCount())
        assertEquals(text.graphemes().take(3).joinToString(""), text.graphemePrefix(3))
    }
}

package com.mwbm.clearlist.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ListTypeTest {
    @Test
    fun `raw values match the server and unknown types read as general`() {
        assertEquals(listOf("grocery", "todo", "packing", "gift", "general"), ListType.entries.map { it.raw })
        assertEquals(ListType.TODO, ListType.fromRaw("todo"))
        assertEquals(ListType.GENERAL, ListType.fromRaw("chores"))
        assertEquals(ListType.GENERAL, ListType.fromRaw(null))
    }
}

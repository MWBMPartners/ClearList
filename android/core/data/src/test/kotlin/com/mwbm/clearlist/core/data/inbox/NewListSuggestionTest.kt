package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** When a new list is suggested for a thing to save (API_CONTRACT §22). */
class NewListSuggestionTest {
    private fun suggested(
        belongs: List<String>,
        vararg names: String,
    ): String? =
        saveModel(
            InboxItemSave(UUID.randomUUID(), "Blue bowl", null, JsonObject(emptyMap())),
            null,
            names.map { DestinationContainer(UUID.randomUUID().toString(), it, "list", lastUsed = 1) },
            emptyList(),
            { emptyList() },
            "alice",
            "2027-03-10",
            DestinationLearningState(),
            null,
            belongs,
        ).newList

    @Test
    fun `the first word names the list when only recently used places are found`() {
        assertEquals("Pottery", suggested(listOf("pottery", "kitchen"), "Days Out"))
    }

    @Test
    fun `none without a word, or when a list already has that name`() {
        assertNull(suggested(emptyList(), "Days Out"))
        assertNull(suggested(listOf("pottery"), "POTTERY"))
    }
}

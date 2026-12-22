package com.mwbm.clearlist.core.data.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What names a capture's row once it was read: the reading's own title, before the file's name (iOS `InboxStore.readTitle`). */
class InboxReadTitleTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun theFirstSubjectNamesTheRowAndTheRestAreCounted() {
        assertEquals("Oak dining table", readTitle(json("""{"subjects":[{"title":" Oak dining table "}]}"""), emptyList()))
        assertEquals(
            "Oak dining table and 2 more",
            readTitle(json("""{"subjects":[{"title":"Oak dining table"},{"title":""},{"title":"Lamp"},{"title":"Rug"}]}"""), emptyList()),
        )
    }

    @Test
    fun aProposalsTitleStandsInWhenTheReadingHasNone() {
        val payloads = listOf(json("""{"plans":[]}"""), json("""{"title":"Dentist"}"""), json("""{"title":"Flight"}"""))
        assertEquals("Dentist and 1 more", readTitle(null, payloads))
        assertEquals("Dentist and 1 more", readTitle(json("""{"subjects":[{"type":"note"}]}"""), payloads))
    }

    @Test
    fun nothingReadNamesNothing() {
        assertNull(readTitle(null, emptyList()))
        assertNull(readTitle(json("""{"subjects":"x"}"""), listOf(json("""{"title":7}"""), json("[]"))))
    }
}

package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxItemPayloads
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** UNI-09: a capture nobody could name claims nothing, and the person can name it and save it (iOS OpenWorldTests). */
class OpenWorldSaveTest {
    @Test
    fun `an unclear capture can be named and saved`() {
        val payload = Json.parseToJsonElement("""{"new_ids":{"item":"00000000-0000-4000-8000-000000000001"},"facts":{"v":1}}""")
        val save = InboxItemPayloads.save(payload)!!
        assertNull(save.title)
        // The card won't file it under a blank name; with one, the name is sent and nothing else is claimed.
        val named = corrected(payload, save, "The thing in the shed", "", null) as JsonObject
        assertEquals(JsonPrimitive("The thing in the shed"), named["title"])
        assertEquals(save.facts, named["facts"])
    }
}

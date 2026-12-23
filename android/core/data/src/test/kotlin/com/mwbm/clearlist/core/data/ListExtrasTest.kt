package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.data.inbox.InboxItemSave
import com.mwbm.clearlist.core.data.inbox.isKeptPrivate
import com.mwbm.clearlist.core.data.inbox.keptListId
import com.mwbm.clearlist.core.data.inbox.saveModel
import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.sign

/** What a list is for, what is remembered about where things go, and what never reminds or is offered twice. Made-up data. */
class ListExtrasTest {
    @Test
    fun `purpose words are ordered by their UTF-8 bytes, unsigned`() {
        // In order: a prefix sorts first; é (C3 A9) and the higher bytes sort after ASCII, though negative as signed bytes;
        // U+FFFD (EF BF BD) sorts before 🍎 (F0 9F 8D 8E), though after it as UTF-16.
        val ordered = listOf("", "Z", "a", "ab", "abc", "b", "z", "\u007F", "\u0080", "é", "éa", "ê", "\uFFFD", "🍎")
        for ((i, a) in ordered.withIndex()) {
            for ((j, b) in ordered.withIndex()) {
                assertEquals(i.compareTo(j).sign, compareUtf8(a, b).sign, "$a against $b")
            }
        }
    }

    @Test
    fun `the purpose suggestion cases shared with iPhone`() {
        val cases =
            Json.parseToJsonElement(IosSources.read("ClearlistTests/ListPurposeSuggestionVectors.json")).jsonObject["cases"]!!.jsonArray
        for (case in cases.map { it.jsonObject }) {
            val concepts = case["concepts"]!!.jsonArray.map { item -> item.jsonArray.map { it.jsonPrimitive.content } }
            val expected = case["expected"]!!.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals(expected, purposeFrom(concepts), case["name"]!!.jsonPrimitive.content)
        }
    }

    private val kiln = CaptureMeaning(null, "pottery class", listOf("pottery", "evening classes"))
    private val target = Destination(false, "list", "a")

    @Test
    fun `a choice is remembered, made a rule when asked, and taken back`() {
        val memory = FilingMemory(InMemoryPreferenceStore(), "me")
        val first = UUID.randomUUID()
        listOf(first, UUID.randomUUID(), UUID.randomUUID()).forEachIndexed { day, item -> memory.record(kiln, item, target, 100 + day) }
        val type = memory.learned(102).first { it.key.startsWith("what:") }
        assertEquals("pottery class", memory.words(type))
        assertEquals(3, memory.chosen.size)
        memory.forget(kiln, first, target)
        assertEquals(2, memory.chosen.size)
        assertTrue(memory.learned(102).isEmpty())

        for (day in 103..105) memory.record(kiln, UUID.randomUUID(), target, day)
        memory.accept(memory.learned(105).first { it.key.startsWith("what:") })
        assertEquals("accepted", memory.rules.single().origin)
        assertEquals("pottery class", memory.rules.single().type)
        assertFalse(memory.learned(105).any { it.key.startsWith("what:") })

        memory.write("  evening   classes ", target)
        memory.write("the", target)
        assertEquals(listOf("pottery class", "evening classes"), memory.rules.map { it.about })
        memory.forgetLearning()
        assertEquals(listOf("evening classes"), memory.rules.map { it.about })
        assertTrue(memory.chosen.isEmpty())
        memory.remove(memory.rules.single().id)
        memory.reset()
        assertTrue(memory.isEmpty)
    }

    @Test
    fun `the items the person placed themselves reach the list's profile`() {
        val list = ClearList(id = UUID.randomUUID(), name = "Somewhere")
        val placed =
            List(2) { ListItem(name = "Thing $it", factsJson = ItemFacts().setConcepts(listOf("glaze")).stored) }
        val save =
            InboxItemSave(
                UUID.randomUUID(),
                "Another",
                null,
                Json.parseToJsonElement(ItemFacts().setConcepts(listOf("glaze")).stored!!) as JsonObject,
            )

        fun from(chosen: Set<String>) =
            saveModel(
                save,
                null,
                listOf(DestinationContainer(id = list.id.toString(), name = list.name, kind = "list")),
                listOf(list),
                { placed },
                "me",
                "2027-01-01",
                DestinationLearningState(),
                null,
                chosen = chosen,
            ).suggestions.first { it.id == list.id.toString() }.field

        assertEquals("contents", from(emptySet()))
        assertEquals("chosen", from(placed.map { it.id.toString() }.toSet()))
    }

    @Test
    fun `two things filed in a playful list bring it first for a third, and reset forgets`() {
        val quacks = ClearList(id = UUID.randomUUID(), name = "Quacks")
        val other = ClearList(id = UUID.randomUUID(), name = "Jobs")
        val memory = FilingMemory(InMemoryPreferenceStore(), "me")
        val filed = listOf(ListItem(name = "Mallard"), ListItem(name = "Teal"))
        for (item in filed) {
            memory.record(CaptureMeaning(null, null, listOf("feathers")), item.id, target, 100, listOf("  bath   toys "))
        }

        fun model() =
            saveModel(
                InboxItemSave(UUID.randomUUID(), "Squeaky frog", null, JsonObject(emptyMap())),
                null,
                listOf(other, quacks).map { DestinationContainer(id = it.id.toString(), name = it.name, kind = "list") },
                listOf(other, quacks),
                { if (it.id == quacks.id) filed else emptyList() },
                "me",
                "2027-01-01",
                DestinationLearningState(),
                null,
                belongs = listOf("bath toys"),
                chosen = memory.chosen,
                keptUnder = memory.keptUnder,
            )

        assertEquals(listOf("bath toys"), memory.keptUnder.values.first())
        assertEquals(quacks.id.toString(), model().suggestions.first().id)
        // It ranks; it never chooses for the person.
        assertTrue(!model().preselect)

        memory.reset()
        assertTrue(memory.keptUnder.isEmpty())
        assertTrue(model().suggestions.none { it.id == quacks.id.toString() && it.field == "chosen" })
        assertTrue(!model().preselect)
    }

    @Test
    fun `filed words still load when stored without them, and undo takes them back`() {
        val prefs = InMemoryPreferenceStore()
        prefs.putString("clearlist.filing.me", """{"chosen":["a"],"rules":[]}""")
        val memory = FilingMemory(prefs, "me")
        assertEquals(setOf("a"), memory.chosen)
        assertTrue(memory.keptUnder.isEmpty())
        val item = UUID.randomUUID()
        memory.record(kiln, item, target, 100, List(8) { "word$it " + "x".repeat(60) })
        assertEquals(6, memory.keptUnder.getValue(item.toString()).size)
        assertTrue(memory.keptUnder.getValue(item.toString()).all { it.length <= 40 })
        memory.forget(kiln, item, target)
        assertTrue(memory.keptUnder.isEmpty())
    }

    @Test
    fun `an item in several lists reminds once, and the kept list is private`() {
        val original = ListItem(name = "Passport")
        val row = ListItem(name = "Passport", sameItemId = original.id)
        val list = ClearList(name = "A")
        val dated = listOf(original to list, row to list)
        assertEquals(listOf(original), dated.remindingOnce(setOf(original.id, row.id)).map { it.first })
        // The item it showed has gone: it is a plain row, and reminds for itself.
        assertEquals(listOf(row), listOf(row to list).remindingOnce(setOf(row.id)).map { it.first })

        assertTrue(isKeptPrivate(ClearList(id = keptListId("me"), name = "Kept"), "me"))
        assertTrue(isKeptPrivate(ClearList(id = keptListId("me"), name = "Kept", backupAccountScope = "me"), "guest"))
        assertFalse(isKeptPrivate(list, "me"))
    }
}

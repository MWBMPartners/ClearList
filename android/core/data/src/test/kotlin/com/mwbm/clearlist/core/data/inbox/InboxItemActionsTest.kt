package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The two item proposals (API_CONTRACT §19.5, §19.6): the shared cases, and what matching, saving and Undo do. */
class InboxItemActionsTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun part(
        part: String,
        new: String,
        old: String? = null,
    ) = InboxDetailPart(part, json(new), old?.let(::json))

    private fun facts(text: String?) = (ItemFacts.read(text) as ItemFacts.Reading.Facts).facts

    @Test
    fun `the device reads the payloads the server accepts and refuses the ones it refuses`() {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, VECTORS).exists()) dir = dir.parentFile
        val root = json(File(checkNotNull(dir), VECTORS).readText()).jsonObject

        fun reads(case: JsonElement): Pair<String, Boolean> {
            val o = case.jsonObject
            val payload = o.getValue("payload")
            val read =
                if (o.getValue("kind").jsonPrimitive.content == ITEM_SAVE_KIND) {
                    InboxItemPayloads.save(payload)
                } else {
                    InboxItemPayloads.details(payload)
                }
            return o.getValue("name").jsonPrimitive.content to (read != null)
        }
        val valid = root.getValue("valid").jsonArray.map(::reads)
        val invalid = root.getValue("invalid").jsonArray.map(::reads)
        assertEquals(8 to 12, valid.size to invalid.size)
        assertEquals(emptyList(), valid.filterNot { it.second }.map { it.first })
        assertEquals(emptyList(), invalid.filter { it.second }.map { it.first })
    }

    @Test
    fun `a capture is offered the list its words fit, and a finished trip never`() {
        fun list(
            name: String,
            purpose: String? = null,
            type: ListType = ListType.GENERAL,
        ) = ClearList(id = UUID.randomUUID(), name = name, purpose = purpose, listType = type)
        val lists = listOf(list("Tank", "Aquarium and fish"), list("Weekly", type = ListType.GROCERY), list("Fish trip"))
        val ended = lists[2].id.toString()
        val containers =
            lists.map {
                val isTrip = it.id.toString() == ended
                val day = if (isTrip) "2026-12-01" else null
                DestinationContainer(it.id.toString(), it.name, if (isTrip) "trip" else "list", lastDay = day)
            }

        fun offered(vararg belongs: String): List<String?> {
            val save = InboxItemSave(UUID.randomUUID(), "Model 40", null, json("""{"v":1,"type":"pump"}""").jsonObject)
            val learning = DestinationLearningState()
            return saveModel(save, null, containers, lists, { emptyList() }, "a", "2026-12-22", learning, null, belongs.toList())
                .suggestions
                .map { it.id }
        }
        assertEquals(emptyList(), offered())
        assertEquals(listOf<String?>(lists[0].id.toString()), offered("aquarium", "fish"))
        assertEquals(listOf<String?>(lists[1].id.toString()), offered("food", "groceries"))
    }

    private val held =
        """{"v":1,"type":"tile","fields":[{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"you"},
        {"id":"f2","label":"Colour","kind":"text","text":"Sage","basis":"printed"}]}"""

    @Test
    fun `what is there already is left out, and a value the person set is shown beside the new one`() {
        val offers =
            checkNotNull(
                InboxDetailRules.offers(
                    listOf(
                        part("type", "\"sample\""),
                        part("summary", "\"Matt tile\""),
                        part("fields", """{"id":"x1","label":"colour","kind":"text","text":"Sage","basis":"seen"}"""),
                        part("fields", """{"id":"f2","label":"PRICE","kind":"money","minor":2650,"currency":"GBP","basis":"printed"}"""),
                        part("fields", """{"id":"f1","label":"Size","kind":"text","text":"20 cm","basis":"printed"}"""),
                    ),
                    held,
                ),
            )
        assertEquals(listOf("summary", "fields", "fields"), offers.map { it.part })
        val (price, size) = offers[1] to offers[2]
        assertEquals(
            "f1",
            price.new.jsonObject
                .getValue("id")
                .jsonPrimitive.content,
        )
        assertTrue(price.replacesTheirs)
        assertNull(size.old)
        assertFalse(
            size.new.jsonObject
                .getValue("id")
                .jsonPrimitive.content in setOf("f1", "f2"),
        )
        assertNull(InboxDetailRules.offers(offers, """{"v":2}"""))
    }

    @Test
    fun `a part is written only where the item still holds what was shown, and Undo leaves a later change`() {
        val colour = """{"id":"f2","label":"Colour","kind":"text","text":"Sage","basis":"printed"}"""
        val parts =
            listOf(
                part("fields", """{"id":"f2","label":"Colour","kind":"text","text":"Olive","basis":"printed"}""", colour),
                part("summary", "\"Matt tile\""),
            )
        val written = checkNotNull(InboxDetailRules.apply(parts, held)?.text)
        assertEquals("Matt tile", facts(written).summary)
        assertEquals(ItemFacts.Value.Text("Olive"), facts(written).fields[1].value)
        // Changed meanwhile: it is not replaced.
        val moved = held.replace("\"Sage\"", "\"Grey\"")
        assertEquals(ItemFacts.Value.Text("Grey"), facts(InboxDetailRules.apply(parts, moved)?.text).fields[1].value)
        assertEquals(0, InboxDetailRules.changedSince(parts, held))
        assertEquals(1, InboxDetailRules.changedSince(parts, moved))
        assertEquals(0, InboxDetailRules.changedSince(parts, written))
        val later = written.replace("Matt tile", "Mine")
        val undone = facts(InboxDetailRules.undo(parts, later)?.text)
        assertEquals("Mine", undone.summary)
        assertEquals(ItemFacts.Value.Text("Sage"), undone.fields[1].value)
    }

    @Test
    fun `undoing the only detail leaves none`() {
        val parts = listOf(part("summary", "\"Matt tile\""))
        val written = InboxDetailRules.apply(parts, null)?.text
        assertEquals(InboxDetailRules.Stored(null), InboxDetailRules.undo(parts, written))
    }

    @Test
    fun `saved facts drop where they were read from and say which links came from a code`() {
        val facts =
            json(
                """{"v":1,"source":{"import":"a"},"links":[{"id":"k1","url":"https://example.com/a","from":"printed"}]}""",
            ) as JsonObject
        val saved = facts(InboxDetailRules.savedFacts(facts, listOf("https://example.com/a")))
        assertEquals(ItemFacts.LinkOrigin.CODE, saved.links.single().from)
        assertNull(saved.source)
        assertNull(InboxDetailRules.savedFacts(json("""{"v":1,"source":{}}""") as JsonObject, emptyList()))
    }

    private companion object {
        const val VECTORS = "supabase/tests/inbox-item-action-vectors.json"
    }
}

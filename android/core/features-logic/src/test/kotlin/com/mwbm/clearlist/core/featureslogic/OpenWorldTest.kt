package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * UNI-09: things nobody listed, through the generic rules the phones run (OpenWorldVectors.json, which
 * supabase/tests/open-world-guard.test.mjs checks against made-up replies, and iOS's OpenWorldTests.swift reads too).
 */
class OpenWorldTest {
    private val things: List<JsonObject> =
        (Json.parseToJsonElement(IosSources.read("ClearlistTests/OpenWorldVectors.json")) as JsonArray).map { it.jsonObject }

    private fun saved(thing: JsonObject) = thing.getValue("saved").jsonObject

    private fun facts(thing: JsonObject) = (ItemFacts.read(saved(thing).getValue("facts").toString()) as ItemFacts.Reading.Facts).facts

    private fun rows(facts: ItemFacts) = ItemDetailsLayout.layout(facts, emptyList(), 0, false).flatMap { it.rows }.map { it.part }

    @Test
    fun `things nobody listed are shown as said and keep their words`() {
        val named = things.filter { "title" in saved(it) }
        assertTrue(named.size >= 4)
        for (thing in named) {
            val name = thing.getValue("name").jsonPrimitive.content
            val facts = facts(thing)
            assertEquals(
                saved(thing)
                    .getValue("facts")
                    .jsonObject
                    .getValue("type")
                    .jsonPrimitive.content,
                facts.type,
                name,
            )
            assertEquals(thing.getValue("rows").jsonArray.map { it.jsonPrimitive.content }, rows(facts).sorted(), name)
            assertEquals(facts.type, CaptureMeaning.of(facts, saved(thing).getValue("title").jsonPrimitive.content).type)
            // Stored and read again, nothing it was called is lost.
            val again = (ItemFacts.read(facts.stored) as ItemFacts.Reading.Facts).facts
            assertEquals(facts.fields.map { it.label } to facts.type, again.fields.map { it.label } to again.type)
        }
    }

    @Test
    fun `an unclear one claims nothing and can still be given a detail or cleared`() {
        val unclear = things.filter { "title" !in saved(it) }
        assertTrue(unclear.size >= 2)
        for (thing in unclear) {
            val facts = facts(thing)
            assertTrue(facts.isEmpty && rows(facts).isEmpty())
            val added = assertNotNull(facts.setField("Where", ItemFacts.Value.Text("Shed")))
            assertTrue(added.remove("fields:${added.fields.single().id}").isEmpty)
        }
    }
}

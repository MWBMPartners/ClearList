package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.RecipeImport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recipe JSON-LD parity with the server (iOS InboxRecipeParityTests, InboxApplierTests.swift, under the same names): the
 * importer reads `supabase/tests/recipe-jsonld-vectors.json` (read in place, never copied) as the server's reader does.
 */
class InboxRecipeParityTest {
    private val vectors: JsonObject by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        val file =
            generateSequence(
                start,
            ) { it.parentFile }.map { File(it, "supabase/tests/recipe-jsonld-vectors.json") }.firstOrNull { it.isFile }
                ?: error("supabase/tests/recipe-jsonld-vectors.json not found above $start")
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun strings(value: kotlinx.serialization.json.JsonElement?): List<String>? =
        (value as? JsonArray)?.map { it.jsonPrimitive.content }

    private fun text(value: kotlinx.serialization.json.JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    @Test
    fun `the importer reads every shared vector as the server does`() {
        val source = vectors.getValue("source_url").jsonPrimitive.content
        val cases = vectors.getValue("cases").jsonArray
        assertTrue(cases.size >= 15)
        for (case in cases) {
            val name =
                case.jsonObject
                    .getValue("name")
                    .jsonPrimitive.content
            val parsed = RecipeImport.parseRecipeFromJsonLd(case.jsonObject.getValue("block").toString(), source)
            val expect = case.jsonObject["expect"] as? JsonObject
            if (expect == null) {
                assertNull(parsed, name)
                continue
            }
            val got = assertNotNull(parsed, name)
            assertEquals(text(expect["name"]), got.name, "$name: name")
            assertEquals(text(expect["imageURL"]), got.imageUrl, "$name: imageURL")
            assertEquals(text(expect["servings"]), got.servings, "$name: servings")
            assertEquals(text(expect["prepTime"]), got.prepTime, "$name: prepTime")
            assertEquals(text(expect["cookTime"]), got.cookTime, "$name: cookTime")
            assertEquals(strings(expect["ingredients"]), got.ingredients, "$name: ingredients")
            assertEquals(strings(expect["instructions"]), got.instructions, "$name: instructions")
            assertEquals(source, got.sourceUrl, "$name: sourceURL")
        }
    }

    @Test
    fun `texts that are not JSON are nothing`() {
        val source = vectors.getValue("source_url").jsonPrimitive.content
        for (case in vectors.getValue("texts").jsonArray) {
            assertNull(
                RecipeImport.parseRecipeFromJsonLd(
                    case.jsonObject
                        .getValue("json")
                        .jsonPrimitive.content,
                    source,
                ),
                case.jsonObject["name"]?.toString(),
            )
        }
    }

    @Test
    fun `durations follow the shared vectors`() {
        for (case in vectors.getValue("durations").jsonArray) {
            assertEquals(
                text(case.jsonObject["out"]),
                RecipeImport.formatIsoDuration(text(case.jsonObject["in"])),
                case.jsonObject["in"].toString(),
            )
        }
    }
}

package com.mwbm.clearlist.core.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A recipe from its pictures on the wire (API_CONTRACT §21). */
class RecipeWireTest {
    private val sent = mutableListOf<Pair<JsonObject, Duration>>()
    private var reply = HttpResponse(200, "")

    private val client =
        AskClient { body, timeout ->
            sent += body to timeout
            reply
        }

    private fun answers(
        body: String,
        status: Int = 200,
    ) {
        reply = HttpResponse(status, body)
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private suspend fun failure(call: suspend () -> Unit): AskFailure =
        try {
            call()
            fail("no refusal")
        } catch (e: AskFailure) {
            e
        }

    @Test
    fun `status and consent use the recipe ops`() =
        runTest {
            answers("""{"v":1,"available":true,"consent":false,"consent_version":1}""")
            assertEquals(AskStatus(available = true, consent = false, consentVersion = 1), client.recipeStatus())
            client.recipeConsent(1)
            client.recipeConsent(null)
            assertEquals(listOf("recipe_status", "recipe_consent", "recipe_consent"), sent.map { it.first.string("op") })
            assertEquals("1", sent[1].first.string("version"))
            assertEquals(JsonNull, sent[2].first["version"])
        }

    @Test
    fun `the pictures go in order with a new unit, two minutes are allowed, and the recipe is read`() =
        runTest {
            answers(
                """{"v":1,"recipe":{"title":"Leek pie","title_printed":false,"servings":2,"prep_minutes":null,"cook_minutes":40,
                "ingredients":["2 leeks"],"steps":["Fry the leeks."],"unclear":true}}""",
            )
            val read = client.recipe(listOf("one", "two"))
            client.recipe(listOf("one"))

            val (body, timeout) = sent.first()
            assertEquals("recipe", body.string("op"))
            assertEquals(listOf("one", "two"), body.getValue("pictures").jsonArray.map { it.jsonPrimitive.content })
            assertEquals(120.seconds, timeout)
            assertEquals(setOf("op", "unit", "pictures"), body.keys)
            assert(body.string("unit") != sent[1].first.string("unit"))
            assertEquals(ReadRecipe("Leek pie", false, 2, null, 40, listOf("2 leeks"), listOf("Fry the leeks."), true), read)
            assertNull(read.prepMinutes)
        }

    @Test
    fun `refusals, a lost connection and an answer with no recipe`() =
        runTest {
            answers("""{"error":"x","code":"limit_reached"}""", 429)
            assertEquals(AskFailure.LimitReached, failure { client.recipe(listOf("a")) })
            answers("""{"error":"x","code":"no_answer"}""", 422)
            assertEquals(AskFailure.NoAnswer, failure { client.recipe(listOf("a")) })
            answers("""{"v":1}""")
            assertEquals(AskFailure.Rejected, failure { client.recipe(listOf("a")) })
            val offline = AskClient { _, _ -> throw java.io.IOException("offline") }
            assertEquals(AskFailure.Unreachable, failure { offline.recipeStatus() })
        }
}

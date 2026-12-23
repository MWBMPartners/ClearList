package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class ListAccessTest {
    @Test
    fun `sensitive words give the iPhone's answers`() {
        val cases =
            Json
                .parseToJsonElement(
                    IosSources.read("ClearlistTests/SensitiveWordsVectors.json"),
                ).jsonObject
                .getValue("cases")
                .jsonArray
        for (case in cases) {
            val o = case.jsonObject
            val text = o.getValue("text").jsonPrimitive.content
            assertEquals(o.getValue("held").jsonPrimitive.boolean, SensitiveWords.isHeld(text), text)
        }
    }

    private val vectors get() = Json.parseToJsonElement(IosSources.read("ClearlistTests/ListAccessVectors.json")).jsonObject

    private fun JsonElement?.string(): String? = this?.jsonPrimitive?.contentOrNull

    private fun JsonObject.flag(name: String): Boolean = getValue(name).jsonPrimitive.boolean

    private fun JsonElement?.strings(): List<String> = this?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    @Test
    fun `the iPhone's locks`() {
        val reasons = ListLockReason.entries.associateBy { it.name.lowercase().replace("_h", "H") }
        for (case in vectors.getValue("locks").jsonArray.map { it.jsonObject }) {
            val lock =
                ListLock.of(
                    case.flag("onlyHere"),
                    case.flag("shared"),
                    case.flag("sensitive"),
                    case["saved"].string(),
                    case["pending"].string(),
                    case["renamed"]?.jsonPrimitive?.boolean == true,
                )
            val reason = case["reason"].string()?.let { reasons.getValue(it) }
            val name = case["name"].string()
            assertEquals(case.flag("isOn"), lock.isOn, name)
            assertEquals(reason, lock.reason, name)
            assertEquals(case.flag("isLeftOut"), lock.isLeftOut, name)
        }
    }

    @Test
    fun `the iPhone's menu words`() {
        for (case in vectors.getValue("words").jsonArray.map { it.jsonObject }) {
            val words = ListMenu.words("", case["purpose"].string(), case["about"].strings() + case["learned"].strings(), emptyList(), "en")
            assertEquals(case["words"].strings(), words, case["name"].string())
        }
    }

    @Test
    fun `a name starts locked by the server's rule`() {
        val cases =
            Json
                .parseToJsonElement(IosSources.read("../supabase/tests/list-matter-vectors.json"))
                .jsonObject
                .getValue("cases")
                .jsonArray
                .map { it.jsonObject }
        val differ =
            cases.filter { case ->
                val parts =
                    case
                        .getValue("text")
                        .jsonPrimitive.content
                        .split("\n")
                ListMatter.isHeld(parts.first(), parts.drop(1)) != case.getValue("held").jsonPrimitive.boolean
            }
        println("list-matter: ${cases.size} cases, agreement ${"%.1f".format(100.0 * (cases.size - differ.size) / cases.size)}%")
        assertEquals(emptyList<String>(), differ.map { it.getValue("text").jsonPrimitive.content })
    }

    @Test
    fun `what a change tells the server`() {
        assertEquals("private", ListLock.state(locked = true, shared = false, sensitive = false))
        assertEquals("open", ListLock.state(locked = false, shared = true, sensitive = false))
        assertEquals("auto", ListLock.state(locked = false, shared = false, sensitive = false))
    }
}

class ListAccessAskTest {
    @Test
    fun `Ask takes a private list only when the person picks it`() {
        val places = listOf(AskContext.Place("a", AskContext.Kind.LIST, "Garden jobs", isPrivate = true))
        val question = "what is left on my garden jobs list"
        assertEquals(
            AskContext.Outcome.Which(AskContext.Ask.PRIVATE_LIST, listOf("a")),
            AskContext.pick(AskContext.Input(question, places)),
        )
        val picked = AskContext.pick(AskContext.Input(question, places, pickedIds = listOf("a")))
        assertEquals(listOf("a"), (picked as AskContext.Outcome.Send).plan.records.map { it.id })
    }
}

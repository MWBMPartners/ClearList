package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.mwbm.clearlist.core.network.inbox.InboxRulesText.Action as Act

/** Ports of iOS InboxRulesTests (InboxRulesTests.swift): how a rule is read, its words and buttons, the row's note and the six RPC calls. */
class InboxRulesTest {
    private class Fake : InboxTransport {
        val calls = ArrayList<Pair<String, JsonObject>>()
        val answers = HashMap<String, Pair<Int, String>>()

        override suspend fun rpc(
            name: String,
            body: JsonObject,
        ): HttpResponse {
            calls += name to body
            val answer = answers[name] ?: (200 to "{}")
            return HttpResponse(answer.first, answer.second)
        }

        fun bodies(name: String): List<JsonObject> = calls.filter { it.first == name }.map { it.second }

        val names: List<String> get() = calls.map { it.first }
    }

    private val ruleId = "aaaaaaaa-0000-4000-8000-000000000001"

    private fun ruleJson(
        id: String = ruleId,
        origin: String = "explicit",
        state: String = "active",
        version: Int = 1,
        outcome: String = "file",
        label: String = "Tesco",
        domain: String = "receipt",
        fields: String = "{}",
    ): String =
        """
        {"id":"$id","origin":"$origin","domain":"$domain","signal":"merchant","value_key":"tesco","label":"$label",
         "outcome":"$outcome","fields":$fields,"min_evidence":5,"support":5,"against":0,"expires_at":"2027-06-18T00:00:00Z",
         "disabled_at":null,"last_used_at":null,"version":$version,"state":"$state","needed":0,
         "explanation":"You said to always file receipts from $label."}
        """.trimIndent()

    private fun model(server: Fake) = InboxRulesModel(InboxRulesApi(server))

    private fun rule(
        state: String = "active",
        version: Int = 3,
        domain: String = "receipt",
    ) = InboxRule(id = ruleId, domain = domain, label = "Tesco", version = version, state = state)

    private val wire =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    private fun decode(text: String): InboxRule = wire.decodeFromString(InboxRule.serializer(), text)

    // Reading

    @Test
    fun `a rule is read with its state explanation and target`() {
        val rule =
            decode(
                ruleJson(
                    origin = "learned",
                    state = "suggested",
                    label = "youtube.com",
                    domain = "link",
                    fields = """{"list_hint":"Watch later"}""",
                ),
            )
        assertEquals(ruleId, rule.id)
        assertEquals("suggested", rule.state)
        assertEquals("Watch later", rule.listHint)
        assertEquals("File in “Watch later”", InboxRulesText.target(rule))
        assertEquals("Links from youtube.com", InboxRulesText.scope(rule))
        assertTrue(rule.explanation.contains("youtube.com"))
    }

    @Test
    fun `a missing field reads as a safe default and never active`() {
        val rule = decode("""{"id":"$ruleId"}""")
        assertEquals("suggested", rule.state, "an unknown rule is only a suggestion")
        assertEquals("file", rule.outcome)
        assertEquals(1, rule.version)
    }

    // Words and buttons

    @Test
    fun `every state has a word and the right buttons`() {
        assertEquals("Suggested", InboxRulesText.stateLabel("suggested"))
        assertEquals("Active", InboxRulesText.stateLabel("active"))
        assertEquals("Paused", InboxRulesText.stateLabel("conflict"))
        assertEquals("Paused", InboxRulesText.stateLabel("disabled"))
        assertEquals("Expired", InboxRulesText.stateLabel("expired"))
        assertEquals(listOf(Act.EDIT, Act.PAUSE, Act.RESET), InboxRulesText.actions("active"))
        assertEquals(listOf(Act.USE, Act.EDIT, Act.RESET), InboxRulesText.actions("suggested"))
        assertEquals(listOf(Act.RESUME, Act.RESET), InboxRulesText.actions("disabled"))
        assertEquals(listOf(Act.USE, Act.RESET), InboxRulesText.actions("expired"))
        for (state in listOf("active", "suggested", "conflict", "expired", "disabled")) {
            assertEquals(Act.RESET, InboxRulesText.actions(state).last(), "reset is always the last button")
        }
        assertEquals("Edit…", InboxRulesText.title(Act.EDIT), "it opens a sheet")
    }

    @Test
    fun `a dismissing rule only suggests and never reads as filing`() {
        assertEquals("Suggest Dismissing", InboxRulesText.target(InboxRule(id = ruleId, label = "Tesco", outcome = "dismiss")))
    }

    // Rows

    private fun action(
        state: String = "applied",
        match: JsonObject? = null,
        kind: String = "receipt.create",
        payload: JsonObject = JsonObject(emptyMap()),
    ) = InboxActionRow(
        id = UUID.randomUUID().toString(),
        importId = UUID.randomUUID().toString(),
        kind = kind,
        payload = payload,
        match = match,
        state = state,
        version = 2,
    )

    private fun ruleMatch(vararg pairs: Pair<String, Any>): JsonObject =
        buildJsonObject {
            put(
                "rule",
                buildJsonObject {
                    for ((key, value) in pairs) if (value is Boolean) put(key, value) else put(key, value as String)
                },
            )
        }

    @Test
    fun `a row filed by a rule says so and one only held back shows the explanation`() {
        val filed = action(match = ruleMatch("automated" to true, "applied" to true, "explanation" to "Always file receipts from Tesco."))
        assertEquals("Filed by your rule: Always file receipts from Tesco.", InboxRulesText.ruleNote(filed))
        val held =
            action(
                state = "proposed",
                match =
                    ruleMatch(
                        "automated" to false,
                        "applied" to true,
                        "explanation" to "Nothing is dismissed for you.",
                    ),
            )
        assertEquals("Nothing is dismissed for you.", InboxRulesText.ruleNote(held))
        assertNull(InboxRulesText.ruleNote(action()), "no rule, no line")
        assertNull(InboxRulesText.ruleNote(action(match = ruleMatch("explanation" to ""))))
    }

    @Test
    fun `always do this is offered only on a confirmed item no rule decided`() {
        assertTrue(InboxRulesText.canOfferAlways(action()))
        assertFalse(InboxRulesText.canOfferAlways(action(state = "proposed")))
        assertFalse(InboxRulesText.canOfferAlways(action(state = "undone")))
        assertFalse(InboxRulesText.canOfferAlways(action(match = ruleMatch("applied" to true, "explanation" to "x"))))
        assertTrue(
            InboxRulesText.canOfferAlways(action(match = ruleMatch("applied" to false, "explanation" to "x"))),
            "a suggestion is not a rule",
        )
    }

    @Test
    fun `a link rules remembers the list it was filed in and nothing else does`() {
        val link =
            action(
                kind = "list.add_link",
                payload =
                    buildJsonObject {
                        put("url", "https://example.com/a")
                        put("list_hint", "Reading")
                    },
            )
        assertEquals("Reading", (InboxRulesText.fieldsFor(link)["list_hint"] as JsonPrimitive).contentOrNull)
        assertTrue(
            InboxRulesText
                .fieldsFor(
                    action(
                        kind = "list.add_link",
                        payload =
                            buildJsonObject {
                                put("url", "https://example.com/a")
                            },
                    ),
                ).isEmpty(),
        )
        assertTrue(
            InboxRulesText.fieldsFor(action(payload = buildJsonObject { put("list_hint", "Reading") })).isEmpty(),
            "only a link has a list",
        )
    }

    // The RPC wiring

    @Test
    fun `the screen loads the rules and whether automation is on`() =
        runBlocking {
            val server = Fake()
            val boots = ruleJson(id = UUID.randomUUID().toString(), state = "suggested", label = "Boots")
            server.answers["inbox_rules"] = 200 to """{"automation":true,"rules":[${ruleJson()},$boots]}"""
            val m = model(server)
            m.load()
            assertEquals(listOf("inbox_rules"), server.names)
            assertTrue(m.isLoaded && m.automation)
            assertEquals(listOf("Tesco", "Boots"), m.rules.map { it.label })
            assertNull(m.message)
        }

    @Test
    fun `a failed load says so and keeps what was there`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rules"] = 200 to """{"rules":[${ruleJson()}]}"""
            val m = model(server)
            m.load()
            server.answers["inbox_rules"] = 503 to "{}"
            m.load()
            assertEquals(1, m.rules.size)
            assertEquals(InboxRulesText.message(InboxApiError.Server(503)), m.message)
        }

    @Test
    fun `using a rule sends the version seen and an empty change then shows the servers answer`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rules"] = 200 to """{"rules":[${ruleJson(origin = "learned", state = "suggested", version = 3)}]}"""
            val m = model(server)
            m.load()
            server.answers["inbox_rule_edit"] = 200 to """{"rule":${ruleJson(state = "active", version = 4)}}"""
            m.use(m.rules[0])
            val body = server.bodies("inbox_rule_edit")[0]
            assertEquals(ruleId, (body["p_rule"] as JsonPrimitive).contentOrNull)
            assertEquals(3, (body["p_version"] as JsonPrimitive).intOrNull)
            assertTrue((body["p_changes"] as JsonObject).isEmpty())
            assertTrue(m.rules[0].state == "active" && m.rules[0].version == 4 && m.rules[0].origin == "explicit")
        }

    @Test
    fun `editing sends the outcome and only a links list name`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rule_edit"] = 200 to """{"rule":${ruleJson()}}"""
            val m = model(server)
            m.edit(rule(domain = "link"), "file", "  Reading ")
            m.edit(rule(domain = "receipt"), "file", "Reading")
            m.edit(rule(domain = "link"), "dismiss", "Reading")
            val sent = server.bodies("inbox_rule_edit").map { it["p_changes"] as JsonObject }
            assertEquals("Reading", ((sent[0]["fields"] as JsonObject)["list_hint"] as JsonPrimitive).contentOrNull)
            assertEquals("file", (sent[0]["outcome"] as JsonPrimitive).contentOrNull)
            assertTrue((sent[1]["fields"] as JsonObject).isEmpty(), "a receipt has no list")
            assertTrue(
                (sent[2]["outcome"] as JsonPrimitive).contentOrNull == "dismiss" && (sent[2]["fields"] as JsonObject).isEmpty(),
                "a dismissal has no fields",
            )
        }

    @Test
    fun `pause and resume use the disable call`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rule_disable"] = 200 to """{"rule":${ruleJson(state = "disabled")}}"""
            val m = model(server)
            m.pause(rule())
            m.resume(rule(state = "disabled"))
            val sent = server.bodies("inbox_rule_disable")
            assertEquals(listOf(true, false), sent.map { (it["p_disabled"] as JsonPrimitive).booleanOrNull })
            assertTrue(sent.all { (it["p_version"] as JsonPrimitive).intOrNull == 3 })
        }

    @Test
    fun `resetting one rule removes it even when the server says it is already gone`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rules"] = 200 to """{"rules":[${ruleJson()}]}"""
            val m = model(server)
            m.load()
            server.answers["inbox_rule_reset"] = 404 to """{"hint":"not_found"}"""
            m.reset(m.rules[0])
            assertTrue(m.rules.isEmpty())
            assertNull(m.message, "a repeat is done, not an error")
            assertEquals(1, (server.bodies("inbox_rule_reset")[0]["p_version"] as JsonPrimitive).intOrNull)
        }

    @Test
    fun `reset all clears every rule through one call`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rules"] =
                200 to """{"rules":[${ruleJson()},${ruleJson(id = UUID.randomUUID().toString(), label = "Boots")}]}"""
            val m = model(server)
            m.load()
            m.resetAll()
            assertEquals("inbox_rules_reset", server.names.last())
            assertTrue(m.rules.isEmpty())
        }

    @Test
    fun `a stale rule is reloaded and says so`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rule_disable"] = 409 to """{"hint":"stale_version","details":"{\"version\":5,\"state\":\"active\"}"}"""
            server.answers["inbox_rules"] = 200 to """{"rules":[${ruleJson(version = 5)}]}"""
            val m = model(server)
            m.pause(rule())
            assertEquals(listOf("inbox_rule_disable", "inbox_rules"), server.names, "it fetches again, never retries blind")
            assertEquals(5, m.rules.firstOrNull()?.version)
        }

    @Test
    fun `always do this sends the action the outcome and the list name`() =
        runBlocking {
            val server = Fake()
            server.answers["inbox_rule_from_action"] = 200 to """{"rule":${ruleJson()}}"""
            val api = InboxRulesApi(server)
            val id = UUID.randomUUID()
            val made = api.fromAction(id, fields = buildJsonObject { put("list_hint", "Reading") })
            assertEquals(ruleId, made.id)
            val body = server.bodies("inbox_rule_from_action")[0]
            assertEquals(id.toString().lowercase(), (body["p_action"] as JsonPrimitive).contentOrNull)
            assertEquals("file", (body["p_outcome"] as JsonPrimitive).contentOrNull)
            assertEquals("Reading", ((body["p_fields"] as JsonObject)["list_hint"] as JsonPrimitive).contentOrNull)
        }

    @Test
    fun `a refusal reads as a plain sentence`() {
        assertEquals(
            "ClearList can't make a rule from this item.",
            InboxRulesText.message(InboxApiError.Refused(InboxApiError.Hint.UNKNOWN)),
        )
        assertTrue(InboxRulesText.message(InboxApiError.Refused(InboxApiError.Hint.STALE_VERSION)).contains("another device"))
        assertTrue(InboxRulesText.message(InboxApiError.Offline).contains("Check your connection"))
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every case of iOS's ClearlistTests/ProjectVectors.json, which iOS runs in `check-projects.sh`, forwards and backwards. */
class ProjectVectorsTest {
    private val taskKeys = setOf("id", "isDone", "isCrossedOut", "isWaiting", "assigneeID", "assigneeName", "due", "sortOrder")
    private val costKeys = setOf("id", "kind", "minor", "currency")

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.content

    private fun JsonObject.whole(key: String) = this.getValue(key).jsonPrimitive.long

    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.boolean ?: false

    private fun JsonObject.items(key: String) = this[key]?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun task(raw: JsonObject): ProjectTask {
        assertTrue(taskKeys.containsAll(raw.keys), "unknown key in $raw")
        return ProjectTask(
            id = raw.text("id")!!,
            isDone = raw.flag("isDone"),
            isCrossedOut = raw.flag("isCrossedOut"),
            isWaiting = raw.flag("isWaiting"),
            assigneeId = raw.text("assigneeID"),
            assigneeName = raw.text("assigneeName"),
            due = raw["due"]?.jsonPrimitive?.long,
            sortOrder = raw["sortOrder"]?.jsonPrimitive?.int ?: 0,
        )
    }

    private fun cost(raw: JsonObject): ProjectCost {
        assertTrue(costKeys.containsAll(raw.keys), "unknown key in $raw")
        return ProjectCost(
            id = raw.text("id")!!,
            kind = ProjectCost.Kind.entries.first { it.raw == raw.text("kind") },
            minor = raw["minor"]?.jsonPrimitive?.long,
            currency = raw.text("currency"),
        )
    }

    /** The summary as iOS encodes it: what is null is left out. */
    private fun json(summary: ProjectSummary): JsonObject {
        fun obj(vararg pairs: Pair<String, Any?>): JsonObject =
            buildJsonObject {
                for ((key, value) in pairs) {
                    when (value) {
                        null -> Unit
                        is JsonElement -> put(key, value)
                        is Boolean -> put(key, JsonPrimitive(value))
                        is Number -> put(key, JsonPrimitive(value))
                        else -> put(key, JsonPrimitive(value.toString()))
                    }
                }
            }
        return obj(
            "nextStep" to summary.nextStep?.let { obj("taskID" to it.taskId, "whose" to it.whose.raw, "when" to it.urgency.raw) },
            "progress" to summary.progress.let { obj("done" to it.done, "total" to it.total, "waiting" to it.waiting) },
            "people" to
                JsonArray(
                    summary.people.map {
                        obj(
                            "id" to it.id,
                            "name" to it.name,
                            "isMe" to it.isMe,
                            "done" to it.done,
                            "open" to it.open,
                            "overdue" to it.overdue,
                        )
                    },
                ),
            "unassigned" to summary.unassigned,
            "money" to JsonArray(summary.money.map { obj("currency" to it.currency, "spent" to it.spent, "planned" to it.planned) }),
            "budget" to summary.budget?.let { obj("minor" to it.minor, "currency" to it.currency, "spent" to it.spent, "left" to it.left) },
            "unknownCosts" to summary.unknownCosts,
            "privateLinks" to summary.privateLinks,
            "isMoneyPartial" to summary.isMoneyPartial,
        )
    }

    @Test
    fun cases() {
        val root = Json.parseToJsonElement(IosSources.read("ClearlistTests/ProjectVectors.json")).jsonObject
        val cases = root.items("cases")
        assertTrue(cases.size >= 20, "ProjectVectors.json has ${cases.size} cases")
        for (c in cases) {
            val tasks = c.items("tasks").map(::task)
            val costs = c.items("costs").map(::cost)
            // Backwards too: nothing depends on the order the records come in.
            for (backwards in listOf(false, true)) {
                val made =
                    ProjectSummary.make(
                        me = c.text("me"),
                        now = c.whole("now"),
                        startOfTomorrow = c.whole("startOfTomorrow"),
                        tasks = if (backwards) tasks.reversed() else tasks,
                        costs = if (backwards) costs.reversed() else costs,
                        budget = c["budget"]?.jsonObject?.let { ProjectBudget(it.whole("minor"), it.text("currency")!!) },
                        linkStates = c["linkStates"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    )
                assertEquals(c.getValue("expected"), json(made), c.text("name"))
            }
        }
    }
}

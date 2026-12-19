package com.mwbm.clearlist.widget

import androidx.compose.ui.graphics.toArgb
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.GroupWidgetModel
import com.mwbm.clearlist.core.featureslogic.InboxWidgetModel
import com.mwbm.clearlist.core.featureslogic.ItemActor
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListWidgetModel
import com.mwbm.clearlist.core.featureslogic.LiveActivityRows
import com.mwbm.clearlist.core.featureslogic.NowNextEntry
import com.mwbm.clearlist.core.featureslogic.TodayModel
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetRelevance
import com.mwbm.clearlist.core.featureslogic.WidgetTimelines
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.testing.iossources.IosSources
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The cross-platform parity proof (docs/widgets/DESIGN.md §11.3): every case of `ios/ClearlistTests/WidgetVectors.json`, which iOS
 * runs in `WidgetModelsTests` and `check-widgets.sh`, through Android's `WidgetModels.kt`, `ItemRules.kt`, the style resolver and the
 * `ListColors` tokens. The file's `about` field says how each group is read. A failing case is fixed in both apps in one change.
 *
 * Where the platforms differ by design (§3.6), the case still runs and its shared part is checked: Android has no tinted or clear
 * rendering, no StandBy and no accessory families, so a `look` case in one of those contexts checks the style only; in the one
 * context Android has (full colour, with a container, not an accessory) it checks `fills` as well.
 */
class WidgetVectorsTest {
    private val root: JsonObject = Json.parseToJsonElement(IosSources.read("ClearlistTests/WidgetVectors.json")).jsonObject

    // The expected number of cases per group: a vector dropped from the file fails here, not silently.
    private val expectedCounts =
        mapOf(
            "rules" to 18,
            "listModel" to 6,
            "leftText" to 4,
            "chips" to 12,
            "today" to 9,
            "chores" to 12,
            "group" to 3,
            "inboxText" to 6,
            "timelines" to 15,
            "relevance" to 10,
            "look" to 8,
            "liveRows" to 4,
            "tokens" to 10,
        )

    private val groups: Map<String, (Case) -> Unit> =
        mapOf(
            "rules" to ::rules,
            "listModel" to ::listModel,
            "leftText" to ::leftText,
            "chips" to ::chips,
            "today" to ::today,
            "chores" to ::chores,
            "group" to ::group,
            "inboxText" to ::inboxText,
            "timelines" to ::timelines,
            "relevance" to ::relevance,
            "look" to ::look,
            "liveRows" to ::liveRows,
            "tokens" to ::tokens,
        )

    @Test
    fun `every case of WidgetVectors json gives the same answer as iOS`() {
        val failures = mutableListOf<String>()
        var checked = 0
        val perGroup = mutableMapOf<String, Int>()
        for ((name, check) in groups) {
            val cases = root[name]?.jsonArray ?: error("$name: no cases")
            assertTrue("$name: no cases", cases.isNotEmpty())
            for (raw in cases) {
                val case = Case(raw.jsonObject)
                perGroup[name] = (perGroup[name] ?: 0) + 1
                checked++
                try {
                    check(case)
                } catch (e: Throwable) {
                    failures += "$name: ${case.name}: ${e.message ?: e}"
                }
            }
        }
        assertEquals("every group ran", expectedCounts, perGroup)
        assertEquals("cases checked", expectedCounts.values.sum(), checked)
        assertTrue("${failures.size} of $checked vectors failed:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun `the file holds only the groups this test runs`() {
        assertEquals(groups.keys + "about", root.keys)
        assertTrue(
            root
                .getValue("about")
                .jsonPrimitive.content
                .contains("Android's WidgetVectorsTest"),
        )
    }

    // Reading a case

    private inner class Case(
        val raw: JsonObject,
    ) {
        val name: String get() = raw["name"]?.jsonPrimitive?.contentOrNull ?: "?"

        fun string(key: String): String = raw[key]?.jsonPrimitive?.contentOrNull ?: error("missing string $key")

        fun optionalString(key: String): String? = raw[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

        fun int(key: String): Int = raw[key]?.jsonPrimitive?.int ?: error("missing int $key")

        fun bool(key: String): Boolean = raw[key]?.jsonPrimitive?.boolean ?: error("missing bool $key")

        fun strings(key: String): List<String> = raw[key]?.jsonArray?.map { it.jsonPrimitive.content } ?: error("missing strings $key")

        fun now(): Instant = Instant.parse(string("now"))

        fun zone(): ZoneId = ZoneId.of(string("tz"))

        fun lists(key: String = "lists"): List<WidgetListSnapshot> = (raw[key] as JsonArray).map { list(it.jsonObject) }

        fun nowNext(): List<NowNextEntry> = (raw["nowNext"] as JsonArray).map { entry(it.jsonObject) }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

    private fun JsonObject.flag(key: String): Boolean? = this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.boolean

    private fun JsonObject.date(key: String): Instant? = str(key)?.let(Instant::parse)

    private fun item(json: JsonObject): WidgetItemSnapshot =
        WidgetItemSnapshot(
            id = json.str("id") ?: "i",
            name = json.str("name") ?: "n",
            emoji = json.str("emoji") ?: "",
            quantity = json["quantity"]?.jsonPrimitive?.double ?: 1.0,
            unit = json.str("unit") ?: "each",
            isChecked = json.flag("isChecked") ?: false,
            category = json.str("category"),
            isPending = json.flag("isPending") ?: false,
            tick = json.str("tick"),
            pendingMine = json.flag("pendingMine"),
            pendingBy = json.str("pendingBy"),
            pendingAt = json.date("pendingAt"),
            addedBy = json.str("addedBy"),
            assignee = json.str("assignee"),
            assignedToMe = json.flag("assignedToMe"),
            dueAt = json.date("dueAt"),
        )

    private fun list(json: JsonObject): WidgetListSnapshot =
        WidgetListSnapshot(
            id = json.getValue("id").jsonPrimitive.content,
            name = json.str("name") ?: "",
            emoji = json.str("emoji") ?: "",
            accentColorHex = json.str("accentColorHex") ?: "#34C759",
            isPinned = json.flag("isPinned") ?: false,
            eventDate = json.date("eventDate"),
            items = (json["items"] as? JsonArray).orEmpty().map { item(it.jsonObject) },
            accountScope = json.str("accountScope"),
            isReadOnly = json.flag("isReadOnly"),
            groupName = json.str("groupName"),
            groupId = json.str("groupID"),
            listType = json.str("listType"),
            isShared = json.flag("isShared"),
            canAdd = json.flag("canAdd"),
            isAdmin = json.flag("isAdmin"),
            needsApproval = json.flag("needsApproval"),
        )

    private fun entry(json: JsonObject): NowNextEntry =
        NowNextEntry(
            tripID = json.getValue("tripID").jsonPrimitive.content,
            tripName = json.str("tripName") ?: "",
            tripEmoji = json.str("tripEmoji") ?: "",
            accentColorHex = json.str("accentColorHex") ?: "",
            stopID = json.str("stopID") ?: "",
            day = json.str("day") ?: "",
            planID = json.getValue("planID").jsonPrimitive.content,
            planName = json.str("planName") ?: "",
            start = checkNotNull(json.date("start")),
            leaveBy = json.date("leaveBy"),
            caption = json.str("caption") ?: "",
            startText = json.str("startText") ?: "",
            journey = json.str("journey"),
            modeSymbol = json.str("modeSymbol"),
            directionsLink = json.str("directionsLink"),
        )

    private fun expect(
        actual: Any?,
        expected: Any?,
        what: String,
    ) {
        if (actual != expected) throw AssertionError("$what: got $actual, expected $expected")
    }

    private fun keys(rows: List<com.mwbm.clearlist.core.featureslogic.WidgetListedItem>) = rows.map { it.key }

    // The groups

    private fun rules(c: Case) {
        val actorJson = c.raw.getValue("actor").jsonObject
        val ruleJson = c.raw.getValue("rules").jsonObject
        val factJson = c.raw.getValue("item").jsonObject
        val role = ShareRole.fromRaw(actorJson.str("role")) ?: ShareRole.EDITOR
        // iOS: the owner is an admin whatever the case says.
        val actor = ItemActor(actorJson.str("userID")?.lowercase(), role, actorJson.flag("isAdmin") == true || role == ShareRole.OWNER)
        val rules =
            ListRules(
                membersAdd = ruleJson.flag("membersAdd") ?: true,
                membersTick = ruleJson.flag("membersTick") ?: true,
                tickApproval = ruleJson.flag("tickApproval") ?: false,
                membersClear = ruleJson.flag("membersClear") ?: true,
                membersDeleteOwn = ruleJson.flag("membersDeleteOwn") ?: true,
            )
        val item =
            ListItem(
                id = UUID.randomUUID(),
                name = "item",
                addedByUserId = factJson.str("addedBy"),
                isChecked = factJson.flag("isTicked") == true,
                tickPendingBy = if (factJson.flag("isPending") == true) "someone" else null,
            )
        expect(ItemRules.canAdd(actor, rules), c.bool("canAdd"), "canAdd")
        expect(ItemRules.canReview(actor), c.bool("isAdmin"), "isAdmin")
        expect(ItemRules.widgetTick(item, actor, rules), c.string("tick"), "tick")
    }

    private fun listModel(c: Case) {
        val list = list(c.raw.getValue("list").jsonObject)
        expect(ListWidgetModel.rows(list, c.int("limit")).map { it.id }, c.strings("rows"), "rows")
        expect(ListWidgetModel.left(list), c.int("left"), "left")
    }

    private fun leftText(c: Case) = expect(ListWidgetModel.leftText(c.int("n")), c.string("text"), "text")

    private fun chips(c: Case) = expect(ListWidgetModel.chips(item(c.raw.getValue("item").jsonObject)), c.strings("chips"), "chips")

    private fun today(c: Case) {
        val model = TodayModel.make(c.lists(), c.nowNext(), c.optionalString("groceryID"), c.now(), c.zone())
        expect(model.next?.planID, c.optionalString("next"), "next")
        expect(keys(model.due), c.strings("due"), "due")
        expect(keys(model.yours), c.strings("yours"), "yours")
        expect(model.shopping.map { it.id }, c.strings("shopping"), "shopping")
    }

    private fun chores(c: Case) {
        val mode = ChoresModel.Mode.fromRaw(c.string("mode")) ?: error("unknown mode")
        val model = ChoresModel.make(c.lists(), mode)
        expect(model.pane.raw, c.string("pane"), "pane")
        expect(keys(model.approvals), c.strings("approvals"), "approvals")
        expect(keys(model.mine), c.strings("mine"), "mine")
        expect(model.done, c.int("done"), "done")
        expect(model.waiting, c.int("waiting"), "waiting")
        expect(model.total, c.int("total"), "total")
    }

    private fun group(c: Case) {
        val json = c.raw.getValue("group").jsonObject
        val group =
            WidgetGroupSnapshot(
                id = json.getValue("id").jsonPrimitive.content,
                name = json.str("name") ?: "",
                emoji = json.str("emoji") ?: "",
                accentColorHex = json.str("accentColorHex") ?: "",
                listIDs = json.getValue("listIDs").jsonArray.map { it.jsonPrimitive.content },
            )
        val model = GroupWidgetModel.make(group, c.lists())
        val rows = model.rows.map { "${it.listID}|${it.emoji}|${it.name}|${it.accentColorHex}|${it.left}|${it.total}" }
        val expected =
            c.raw
                .getValue("rows")
                .jsonArray
                .map { row -> row.jsonArray.joinToString("|") { it.jsonPrimitive.content } }
        expect(rows, expected, "rows")
        expect(model.totalLeft, c.int("totalLeft"), "totalLeft")
    }

    private fun inboxText(c: Case) {
        val snapshot =
            c.raw["snapshot"]?.takeIf { it !is JsonNull }?.jsonObject?.let {
                WidgetInboxSnapshot(it.getValue("count").jsonPrimitive.int, it.getValue("enabled").jsonPrimitive.boolean)
            }
        expect(InboxWidgetModel.text(snapshot), c.string("text"), "text")
    }

    private fun timelines(c: Case) {
        val now = c.now()
        val zone = c.zone()
        val dates =
            when (c.string("kind")) {
                "list" ->
                    WidgetTimelines.listDates(
                        c.optionalString("eventDate")?.let(Instant::parse),
                        c.strings("dueDates").map(Instant::parse),
                        now,
                        zone,
                    )
                "today" -> {
                    val entries = c.nowNext()
                    expect(WidgetTimelines.todayReloadAt(entries, now, zone).toString(), c.string("reloadAt"), "reloadAt")
                    WidgetTimelines.todayDates(entries, now, zone)
                }
                else -> error("unknown kind")
            }
        expect(dates.map { it.toString() }, c.strings("dates"), "dates")
    }

    private fun relevance(c: Case) {
        val now = c.now()
        val zone = c.zone()
        val model = TodayModel.make(c.lists(), c.nowNext(), c.optionalString("groceryID"), now, zone)
        val score = WidgetRelevance.today(model, now, zone)
        expect(
            score.score,
            c.raw
                .getValue("score")
                .jsonPrimitive.double,
            "score",
        )
        val seconds =
            c.raw["durationSeconds"]
                ?.takeIf { it !is JsonNull }
                ?.jsonPrimitive
                ?.double
        expect(score.duration, seconds, "duration")
    }

    private fun look(c: Case) {
        val choice = WidgetStyleChoice.fromRaw(c.string("option"))
        val look = WidgetStyleResolver.look(choice, c.optionalString("appStyle"), sdkInt = 34)
        expect(look.style.name.lowercase(), c.string("style"), "style")
        val androidContext = c.bool("isFullColor") && c.bool("showsContainerBackground") && !c.bool("isAccessory")
        if (androidContext) expect(look.fills, c.bool("fills"), "fills")
    }

    private fun liveRows(c: Case) {
        val rows = LiveActivityRows.fallback(c.string("listID"), c.lists(), c.int("limit"))
        expect(rows.map { it.id }, c.strings("items"), "items")
    }

    private fun tokens(c: Case) {
        val hex = c.string("hex")
        val fill = c.raw.getValue("widgetFill").jsonObject
        val pastel = c.raw.getValue("pastel").jsonObject
        expect(hex(ListColors.widgetFill(hex, darkMode = false)), fill.getValue("light").jsonPrimitive.content, "widgetFill light")
        expect(hex(ListColors.widgetFill(hex, darkMode = true)), fill.getValue("dark").jsonPrimitive.content, "widgetFill dark")
        expect(hex(ListColors.pastel(hex, darkMode = false)), pastel.getValue("light").jsonPrimitive.content, "pastel light")
        expect(hex(ListColors.pastel(hex, darkMode = true)), pastel.getValue("dark").jsonPrimitive.content, "pastel dark")
    }

    private fun hex(color: androidx.compose.ui.graphics.Color): String = "#%06X".format(color.toArgb() and 0xFFFFFF)
}

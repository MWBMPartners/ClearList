package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ios/ClearlistTests/HomeFeedVectors.json through [HomeFeed], [StockEstimate] and [ShellRouting] (iOS `HomeFeedVectorRunner`).
 * A test of the build: the iOS tree is not on a device.
 */
class HomeFeedVectorsTest {
    @Test
    fun `every shared vector holds`() {
        var checked = 0
        val failures = mutableListOf<String>()

        fun check(
            name: String,
            got: Any?,
            want: Any?,
        ) {
            checked++
            if (got != want) failures += "$name:\n  got  $got\n  want $want"
        }
        for (case in VectorCases.read(FILE, "feeds")) {
            val made =
                HomeFeed.make(
                    facts(case.obj("facts")!!),
                    prefs(case.obj("prefs")!!),
                    case.instant("now")!!,
                    ZoneId.of(case.text("tz")),
                    case.flag("limited")!!,
                )
            val expected =
                case.objects("expect").map { Triple(it.text("section")!!, it.strings("ids"), it.getValue("more").jsonPrimitive.int) }
            val actual = made.blocks.map { block -> Triple(block.section.raw, block.cards.map { it.id }, block.more) }
            check("feed: ${case.text("name")}", actual, expected)
            for ((id, fields) in case.obj("cards").orEmpty()) {
                val card = made.blocks.flatMap { it.cards }.firstOrNull { it.id == id }
                val want = fields.jsonObject.mapValues { it.value.jsonPrimitive.content }
                check("card: ${case.text("name")}: $id", card?.let { values(it).filterKeys(want::containsKey) }, want)
            }
        }
        for (case in VectorCases.read(FILE, "stock")) {
            val made = StockEstimate.make(case.instants("purchases"), case.instant("now")!!, ZoneId.of(case.text("tz")))
            val expected =
                case.obj("expect")?.let {
                    StockEstimate(it.int("typicalDays")!!, it.int("elapsedDays")!!, it.text("lastDay")!!, it.flag("isSteady")!!)
                }
            check("stock: ${case.text("name")}", made, expected)
            case.obj("expect")?.let { check("low: ${case.text("name")}", made?.isLikelyLow, it.flag("isLikelyLow")) }
        }
        // Cases for the two-tab shell (`v2` false) went with it (D48).
        for (case in VectorCases.read(FILE, "routing").filter { it.flag("v2") != false }) {
            val landing =
                ShellRouting.landing(tab(case.text("wanted")!!), tab(case.text("current")!!))
            check(
                "routing: ${case.text("wanted")} from ${case.text("current")}",
                landing,
                ShellRouting.Landing(tab(case.text("tab")!!), case.flag("opensInsights")!!),
            )
        }
        for (case in VectorCases.read(FILE, "initial").filter { it.flag("v2") != false }) {
            check(
                "initial: ${case.text("start")}, request ${case.flag("hasOpenRequest")}",
                ShellRouting.initial(StartScreen.fromRaw(case.text("start")!!)!!, case.flag("hasOpenRequest")!!),
                tab(case.text("tab")!!),
            )
        }
        assertEquals("", failures.joinToString("\n"))
        assertTrue(checked >= 113, "only $checked checks")
    }

    /** The fields a case may name, as text. */
    private fun values(card: HomeCard): Map<String, String?> =
        mapOf(
            "fingerprint" to card.fingerprint,
            "count" to card.count?.toString(),
            "slot" to card.slot?.toString(),
            "done" to card.done?.toString(),
            "total" to card.total?.toString(),
            "step" to card.step,
            "stepName" to card.stepName,
        )

    private fun tab(name: String) = ShellTab.entries.first { it.name.equals(name, ignoreCase = true) }

    private fun JsonObject.instant(key: String) = text(key)?.let(Instant::parse)

    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.int(key: String) = this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.doubleOrNull

    private fun JsonObject.strings(key: String) = this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    private fun JsonObject.instants(key: String) = strings(key).map(Instant::parse)

    private fun facts(o: JsonObject) =
        HomeFeedFacts(
            lists = o.objects("lists").map(::list),
            nowNext = o.objects("nowNext").map(::entry),
            trips = o.objects("trips").map(::trip),
            groceryID = o.text("groceryID"),
            inboxToReview = o.int("inboxToReview")!!,
            stock =
                o.objects("stock").map {
                    HomeStockFact(it.text("name")!!, it.text("emoji").orEmpty(), it.instants("purchases"))
                },
            meals =
                o.objects("meals").map {
                    HomeMealFact(
                        it.text("listID")!!,
                        it.text("itemID")!!,
                        it.text("name")!!,
                        it.text("date")!!,
                        it.int("slot")!!,
                        it.flag("isDone") == true,
                    )
                },
            mealShopping = o.obj("mealShopping").orEmpty().mapValues { it.value.jsonPrimitive.int },
        )

    private fun list(o: JsonObject) =
        WidgetListSnapshot(
            id = o.text("id")!!,
            name = o.text("name")!!,
            emoji = o.text("emoji")!!,
            accentColorHex = o.text("accentColorHex")!!,
            isPinned = o.flag("isPinned")!!,
            budget = o.number("budget"),
            estimatedSpend = o.number("estimatedSpend"),
            eventDate = o.instant("eventDate"),
            listType = o.text("listType"),
            isShared = o.flag("isShared"),
            canAdd = o.flag("canAdd"),
            isAdmin = o.flag("isAdmin"),
            isProject = o.flag("isProject"),
            isReadOnly = o.flag("isReadOnly"),
            items =
                o.objects("items").map {
                    WidgetItemSnapshot(
                        id = it.text("id")!!,
                        name = it.text("name")!!,
                        emoji = it.text("emoji")!!,
                        quantity = it.number("quantity")!!,
                        unit = it.text("unit")!!,
                        isChecked = it.getValue("isChecked").jsonPrimitive.boolean,
                        isPending = it.flag("isPending") ?: false,
                        pendingBy = it.text("pendingBy"),
                        pendingAt = it.instant("pendingAt"),
                        assignee = it.text("assignee"),
                        assignedToMe = it.flag("assignedToMe"),
                        dueAt = it.instant("dueAt"),
                    )
                },
        )

    private fun entry(o: JsonObject) =
        NowNextEntry(
            tripID = o.text("tripID")!!,
            tripName = o.text("tripName")!!,
            tripEmoji = o.text("tripEmoji")!!,
            accentColorHex = o.text("accentColorHex")!!,
            stopID = o.text("stopID")!!,
            day = o.text("day")!!,
            planID = o.text("planID")!!,
            planName = o.text("planName")!!,
            start = o.instant("start")!!,
            leaveBy = o.instant("leaveBy"),
            caption = o.text("caption")!!,
            startText = o.text("startText")!!,
            journey = o.text("journey"),
            modeSymbol = o.text("modeSymbol"),
        )

    private fun trip(o: JsonObject) =
        HomeTripFact(
            id = o.text("id")!!,
            name = o.text("name")!!,
            emoji = o.text("emoji")!!,
            accentColorHex = o.text("accentColorHex")!!,
            startDay = o.text("startDay")!!,
            endDay = o.text("endDay")!!,
            zoneID = o.text("zoneID")!!,
            unpacked = o.int("unpacked") ?: 0,
            deadlines =
                o.objects("deadlines").map {
                    HomeTripFact.Deadline(
                        it.text("planID")!!,
                        it.text("name")!!,
                        it.text("stopID")!!,
                        it.text("cancelBy")!!,
                        it.text("day"),
                    )
                },
            done = o.int("done"),
            total = o.int("total"),
            step = o.obj("step")?.let { HomeTripFact.Step(it.text("kind")!!, it.text("name")) },
            clashes =
                o.objects("clashes").map {
                    HomeTripFact.Clash(
                        it.text("stopID")!!,
                        it.text("day")!!,
                        it.text("planID")!!,
                        it.text("planName")!!,
                        it.text("otherName")!!,
                    )
                },
        )

    private fun prefs(o: JsonObject) =
        HomeFeedPrefs(
            hiddenSections = o.strings("hiddenSections").map { HomeSection.fromRaw(it)!! }.toSet(),
            mutedKinds = o.strings("mutedKinds").map { HomeCardKind.fromRaw(it)!! }.toSet(),
            dismissed =
                o.obj("dismissed")!!.mapValues { (_, value) ->
                    HomeFeedPrefs.Dismissal(value.jsonObject.text("fingerprint")!!, value.jsonObject.instant("at")!!)
                },
            snoozed = o.obj("snoozed")!!.mapValues { (_, value) -> Instant.parse(value.jsonPrimitive.content) },
            opens = o.obj("opens")!!.mapValues { (_, value) -> value.jsonArray.map { Instant.parse(it.jsonPrimitive.content) } },
        )

    private companion object {
        const val FILE = "HomeFeedVectors.json"
    }
}

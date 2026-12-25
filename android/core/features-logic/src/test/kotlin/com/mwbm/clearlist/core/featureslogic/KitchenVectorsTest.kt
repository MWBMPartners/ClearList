package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.strings
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import com.mwbm.clearlist.core.wear.CookingGlance
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ios/ClearlistTests/KitchenVectors.json through [Kitchen], [CookControl] and Home's "cook it again" (iOS `KitchenTests`). */
class KitchenVectorsTest {
    private fun JsonObject.value(key: String): JsonPrimitive = getValue(key).jsonPrimitive

    private fun bought(case: JsonObject) = case.objects("bought").map { Kitchen.Bought(it.text("name")!!, it.text("day")!!) }

    private fun cases(section: String): List<JsonObject> = VectorCases.read(FILE, section).also { check(it.isNotEmpty()) }

    @Test
    fun `probably at home`() {
        for (case in cases("atHome")) {
            val want =
                case.obj("expect")!!.mapValues {
                    val hint = it.value.jsonObject
                    Kitchen.Hint(Kitchen.Hint.Kind.valueOf(hint.text("kind")!!.uppercase()), hint.value("days").int)
                }
            assertEquals(want, Kitchen.atHome(case.strings("ingredients"), bought(case), case.text("today")!!), case.text("name"))
        }
    }

    @Test
    fun `using up what was bought`() {
        for (case in cases("reuse")) {
            val candidates =
                case.objects("candidates").map {
                    Kitchen.Dish(it.text("id")!!, it.text("name")!!, it.strings("ingredients"), it.value("planned").boolean)
                }
            val want =
                case.objects("expect").map {
                    Kitchen.Reuse(
                        it.text("id")!!,
                        it.text("name")!!,
                        it.value("planned").boolean,
                        it.strings("shared"),
                        it.value("days").int,
                    )
                }
            val got =
                Kitchen.reuse(case.strings("base"), candidates, case.strings("excluding").toSet(), bought(case), case.text("today")!!)
            assertEquals(want, got, case.text("name"))
        }
    }

    @Test
    fun `receipt prices only`() {
        for (case in cases("price")) {
            val prices =
                case.objects("prices").map {
                    Kitchen.Price(it.text("name")!!, it.value("minor").long, it.text("currency")!!, it.text("day")!!)
                }
            val want =
                case.obj("expect")?.let {
                    Kitchen.Estimate(
                        it.value("minor").long,
                        it.text("currency")!!,
                        it.value("priced").int,
                        it.value("of").int,
                        it.value("oldestDays").int,
                    )
                }
            val got = Kitchen.estimate(case.strings("ingredients"), prices, case.text("preferred")!!, case.text("today")!!)
            assertEquals(want, got, case.text("name"))
        }
    }

    @Test
    fun `which step a control means`() {
        for (case in cases("control")) {
            val statuses =
                case.getValue("statuses").jsonArray.map { pair ->
                    val (id, status) = pair.jsonArray.map { it.jsonPrimitive.content }
                    id to CookPlan.Status.valueOf(status.uppercase())
                }
            val action = CookControl.Action.fromRaw(case.text("action"))!!
            assertEquals(case.text("expect"), CookControl.step(action, statuses, case.text("focus"), case.text("named")), case.text("name"))
        }
    }

    @Test
    fun `cook it again`() {
        for (case in cases("cookAgain")) {
            val now = Instant.ofEpochSecond(case.value("now").long)
            val facts =
                HomeFeedFacts(
                    recipes =
                        case.objects("recipes").map {
                            HomeRecipeFact(it.text("id")!!, it.text("name")!!, Instant.ofEpochSecond(it.value("lastCooked").long))
                        },
                    meals =
                        case.objects("meals").map {
                            HomeMealFact("l", it.text("name")!!, it.text("name")!!, it.text("date")!!, 2, it.value("done").boolean)
                        },
                )
            val dismissed =
                case.obj("dismissed")?.let { mapOf(it.text("id")!! to HomeFeedPrefs.Dismissal(it.text("fingerprint")!!, now)) }
            val prefs = HomeFeedPrefs(dismissed = dismissed.orEmpty())
            val shown =
                HomeFeed
                    .make(facts, prefs, now, ZoneId.of("Europe/London"))
                    .blocks
                    .filter { it.section == HomeSection.SUGGESTIONS }
                    .flatMap { block -> block.cards.map { it.id } }
            assertEquals(case.strings("expect"), shown, case.text("name"))
        }
    }

    @Test
    fun `the cooked log`() {
        for (case in cases("cookedLog")) {
            val prefs =
                case.objects("records").fold(HomeFeedPrefs()) { prefs, record ->
                    prefs.recordCooked(record.strings("titles"), Instant.ofEpochSecond(record.value("at").long))
                }
            val want = case.obj("expect")!!.mapValues { Instant.ofEpochSecond(it.value.jsonPrimitive.long) }
            assertEquals(want, prefs.cooked, case.text("name"))
            assertEquals(prefs, HomeFeedPrefs.decode(prefs.encoded()))
            assertEquals(want, prefs.reset().cooked)
        }
    }

    @Test
    fun `the step in hand carries its text and timer, and nothing more`() {
        val document =
            RecipeDocument(
                title = "Pasta",
                seq = 2,
                steps =
                    listOf(
                        RecipeDocument.Step("s1", "a".repeat(300), minutes = 10, handsOn = true),
                        RecipeDocument.Step("s2", "Rest.", minutes = 5, handsOn = false),
                    ),
            )
        val payload = CookPayload.make(listOf(CookingDish(document)), serveAt = 1_000_000 + 3_600)
        val anchor = CookAnchor(1_000_000, CookClock(5_000_000, 10, "a"))
        var state = CookSessionState(payload, startedAt = 1_000_000, cooks = listOf("me"), me = "me", anchor = anchor)

        val first = CookingGlance.make(state, 1_000_000)!!
        assertEquals(CookingGlance.Status.READY, first.status)
        assertEquals(1 to 2, first.number to first.total)
        assertNull(first.endsAt)
        assertEquals(CookingGlance.MAX_TEXT, first.text.length)

        state = state.copy(events = listOf(CookEvent("1", "started", first.stepId, 1_000_000, "me")))
        val running = CookingGlance.make(state, 1_000_060)!!
        assertEquals(540, running.remaining)
        // On the phone's clock, not the session's.
        assertEquals(Instant.ofEpochSecond(5_000_600), running.endsAt)
        assertEquals(true, running.isTimeUp(Instant.ofEpochSecond(5_000_600)))
        assertEquals(running, CookingGlance.decode(running.encode()))

        assertNull(CookingGlance.make(null, 0))
        state = state.copy(events = payload.steps.mapIndexed { i, step -> CookEvent("$i", "finished", step.id, 1_000_001, "me") })
        assertNull(CookingGlance.make(state, 1_000_100))
    }

    @Test
    fun `step by step, the timer that ends soonest is what shows`() {
        val document =
            RecipeDocument(
                title = "Pasta",
                seq = 3,
                steps =
                    listOf(
                        RecipeDocument.Step("s1", "Simmer for 10 minutes."),
                        RecipeDocument.Step("s2", "Rest for 5 minutes."),
                        RecipeDocument.Step("s3", "Serve."),
                    ),
            )
        val payload = CookPayload.stepByStep(listOf(CookingDish(document)))
        val (simmer, rest, serve) = payload.steps.map { it.id }
        val anchor = CookAnchor(1_000_000, CookClock(5_000_000, 10, "a"))
        var state = CookSessionState(payload, startedAt = 1_000_000, cooks = listOf("me"), me = "me", anchor = anchor, shown = serve)
        assertEquals(serve, CookingGlance.make(state, 1_000_000)!!.stepId)

        state =
            state.copy(
                events = listOf(CookEvent("1", "started", simmer, 1_000_000, "me"), CookEvent("2", "started", rest, 1_000_000, "me")),
            )
        val shown = CookingGlance.make(state, 1_000_060)!!
        assertEquals(rest, shown.stepId)
        assertEquals(240, shown.remaining)
    }

    private companion object {
        const val FILE = "KitchenVectors.json"
    }
}

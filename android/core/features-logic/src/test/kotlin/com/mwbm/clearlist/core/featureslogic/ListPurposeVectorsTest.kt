package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import com.mwbm.clearlist.core.model.ListType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/ListPurposeVectors.json through the filing rules; UniversalAnswers.swift answers the same way. */
class ListPurposeVectorsTest {
    private val destinations = DestinationVectorsTest()

    @Test
    fun `every vector`() {
        UniversalVectors.check("ListPurposeVectors.json", 100, ::answer)
    }

    /** `lists` are both the containers and what is in them; the rest of the input is what each rule asks for. */
    internal fun answer(o: JsonObject): JsonObject {
        val lists = o.objects("lists")
        val profiles =
            lists.map { list ->
                ListPurpose.profile(
                    list.text("id")!!,
                    list.text("name").orEmpty(),
                    list.text("purpose"),
                    many(list) + list.objects("items").map(::item),
                    ListType.fromRaw(list.text("type")).everydayWords,
                    strings(list["about"]),
                )
            }
        val learned = o["learn"]?.let { learn(o.objects("learn")) }
        val meaning =
            UniversalVectors.facts(o["facts"])?.let { CaptureMeaning.of(it, o.text("title"), strings(o["belongs"])) }
                ?: o.obj("meaning")?.let(::meaning)
        val result = meaning?.let { DestinationSuggest.suggest(suggestInput(o, lists, it, profiles, learned)) }
        val kept =
            o["kept"]?.let {
                o.objects("kept").map {
                    KeptItem(
                        it.text("id")!!,
                        it.text("title").orEmpty(),
                        it.text("type"),
                        strings(it["concepts"]).orEmpty(),
                        it.flag("confirmed") ?: true,
                    )
                }
            }
        return json(
            "profiles" to UniversalVectors.encode(profiles),
            "words" to strings(o["words"])?.map { UniversalVectors.encode(ListPurpose.words(it)) },
            "forms" to strings(o["forms"])?.map(ListPurpose::form),
            "meaning" to meaning?.let { UniversalVectors.encode(it) },
            "clear" to meaning?.isClear,
            "rank" to meaning?.let { UniversalVectors.encode(ListPurpose.rank(it, profiles)) },
            "suggestions" to
                result?.suggestions?.map {
                    json(
                        "calendar" to it.calendar,
                        "kind" to it.kind,
                        "id" to it.id,
                        "reason" to it.reason,
                        "count" to it.count,
                        "by" to it.by,
                        "field" to it.field,
                        "words" to it.words,
                    )
                },
            "first" to result?.suggestions?.firstOrNull()?.let { it.id ?: it.kind ?: "calendar" },
            "reasons" to result?.suggestions?.map { it.reason },
            "preselect" to result?.preselect,
            "check" to
                result?.check?.let {
                    json("understanding" to it.understanding, "evidence" to it.evidence, "match" to it.match, "risk" to it.risk)
                },
            "learned" to learned?.state?.entries?.map { it.key },
            "cluster" to
                kept?.let { RelatedCluster.find(it, profiles, strings(o["dismissed"]).orEmpty()) }?.let { UniversalVectors.encode(it) },
        )
    }

    private fun JsonObject.flag(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

    private fun strings(json: JsonElement?): List<String>? = (json as? JsonArray)?.map { it.jsonPrimitive.content }

    private fun item(o: JsonObject) =
        PurposeItem(
            o.text("title").orEmpty(),
            o.text("type"),
            strings(o["concepts"]).orEmpty(),
            o.flag("chosen") ?: false,
            strings(o["belongs"]).orEmpty(),
            o["since"]?.jsonPrimitive?.intOrNull,
        )

    /** `many`: [{"count", …item}], for big lists. "#" in a title is the number. */
    private fun many(list: JsonObject): List<PurposeItem> =
        list.objects("many").flatMap { group ->
            val one = item(group)
            List(group["count"]!!.jsonPrimitive.intOrNull!!) { one.copy(title = one.title.replace("#", it.toString())) }
        }

    private fun meaning(o: JsonObject?) =
        CaptureMeaning(
            o?.text("title"),
            o?.text("type"),
            strings(o?.get("concepts")).orEmpty(),
            o?.text("evidence") ?: "printed",
            o?.flag("confirmed") ?: false,
            strings(o?.get("belongs")),
        )

    private fun destination(o: JsonObject) = Destination(o.flag("calendar")!!, o.text("kind"), o.text("id"))

    private fun learn(steps: List<JsonObject>): MeaningLearningState {
        var state: MeaningLearningState? = null
        for (step in steps) {
            val account = step.text("account") ?: "me"
            val what = meaning(step.obj("meaning"))
            val choice = destination(step.obj("choice")!!)
            val day = CivilDate.day(step.text("day")!!)!!
            repeat(step["times"]?.jsonPrimitive?.intOrNull ?: 1) {
                state =
                    when (step.text("op") ?: "record") {
                        "record" -> MeaningLearning.record(state, account, what, choice, day)
                        "undo" -> MeaningLearning.undo(state, account, what, choice)
                        else -> MeaningLearning.correct(state, account, what, choice, destination(step.obj("to")!!), day)
                    }
            }
        }
        return state!!
    }

    private fun suggestInput(
        o: JsonObject,
        lists: List<JsonObject>,
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
        learned: MeaningLearningState?,
    ): DestinationInput {
        val containers =
            lists.map {
                JsonObject(
                    mapOf("name" to json("n" to "").getValue("n"), "kind" to json("n" to "list").getValue("n")) +
                        json("editable" to true, "archived" to false) + it,
                )
            }
        val plain =
            destinations.suggestInput(
                JsonObject(
                    json("type" to "notSure", "today" to "2027-03-01") + o.filterKeys { it !in setOf("title", "learned", "lists") } +
                        ("containers" to JsonArray(containers)),
                ),
            )
        return plain.copy(
            title = meaning.title,
            capture =
                CaptureContext(
                    meaning = meaning,
                    startedIn = o.obj("startedIn")?.let(::destination),
                    rules =
                        o.objects("rules").map {
                            FilingRule(
                                it.text("origin")!!,
                                it.text("type"),
                                strings(it["concepts"]),
                                it.text("sender"),
                                destination(it.obj("target")!!),
                                it.text("until"),
                            )
                        },
                    related = o.obj("related")?.let(::destination),
                    profiles = profiles,
                    account = o.text("account") ?: "me",
                    learned = learned,
                    choice =
                        o.obj("choice")?.let {
                            ReadingChoice(it.text("list"), strings(it["also"]).orEmpty(), it.text("fit")!!, strings(it["menu"])!!)
                        },
                    alike = o.objects("alike").map { ListAlike(it.text("id")!!, it.text("score")!!.toDouble()) },
                ),
        )
    }

    /** The bound is generous; the point is that nothing here grows with the square of the lists or the items. */
    @Test
    fun `2,000 lists and 20,000 items are quick`() {
        fun concept(n: Int) = "kind${'a' + n % 26}${n}x"

        // The processor's time, not the wall's: another build on the machine changes nothing.
        fun <T> quick(work: () -> T): T {
            val from = ManagementFactory.getThreadMXBean().currentThreadCpuTime
            return work().also { assertTrue(ManagementFactory.getThreadMXBean().currentThreadCpuTime - from < 5_000_000_000) }
        }
        val containers =
            List(
                2000,
            ) { DestinationContainer("l$it", "List ${concept(it)}", "list", editable = true, archived = false, lastUsed = it.toLong()) }
        val profiles =
            quick {
                containers.mapIndexed { list, container ->
                    val items =
                        List(10) {
                            PurposeItem(
                                "Thing ${concept(list * 10 + it)} here",
                                concept(list % 97),
                                listOf(concept(list), "shared word", concept(it)),
                            )
                        }
                    ListPurpose.profile(container.id, container.name, null, items)
                }
            }
        val meaning = CaptureMeaning("Thing", concept(5), listOf(concept(1234), "shared word", concept(3)), "printed")
        val input =
            DestinationInput(
                type = "notSure",
                title = "Thing",
                containers = containers,
                today = "2027-03-01",
                capture = CaptureContext(meaning, profiles = profiles),
            )
        assertEquals("l1234", quick { DestinationSuggest.suggest(input) }.suggestions.first().id)
        val kept = List(20_000) { KeptItem("k$it", "Thing", null, listOf("shared word", concept(it / 5), concept(it % 40)), true) }
        quick { RelatedCluster.find(kept, profiles) }
    }
}

package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How the app learns where a person puts things, measured over time (iOS `FilingLearningRunner`, which must give the same
 * figures). Made-up people file things for simulated weeks (`ios/ClearlistTests/FilingLearningScenarios.json`, made by
 * `supabase/eval/learning/make.mjs`); after 0, 5, 10, 20 and 50 filings the test asks, for things the person never filed,
 * which list comes first. It drives the app's own code and storage and no copy of the rules: [FilingMemory] and
 * [InboxMeaningStore] over a [PreferenceStore], and [saveModel], which the review screen is made from. The same file's
 * `cases` check single behaviours (a correction, an undo, a relaunch, Forget, sign-out…).
 *
 * The curve is printed: `./gradlew :core:data:testDebugUnitTest --tests '*FilingLearningTest*' -i | grep -A16 'right list first'`.
 */
class FilingLearningTest {
    private class Thing(
        json: JsonObject,
    ) {
        val title: String = json.text("title")!!
        val type: String? = json.text("type")
        val concepts: List<String> = json.texts("concepts")
        val belongs: List<String> = json.texts("belongs")

        /** As a reading of a real capture gives them: something printed, without which no list may be marked. */
        val facts: JsonObject =
            buildJsonObject {
                put("v", 1)
                put("concepts", JsonArray(concepts.map(::JsonPrimitive)))
                if (type != null) {
                    put("type", type)
                    put(
                        "fields",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("id", "f1")
                                    put("label", "Seen")
                                    put("kind", "text")
                                    put("basis", "printed")
                                    put("text", title)
                                },
                            )
                        },
                    )
                }
            }
        val stored: ItemFacts = factsOf(facts.toString()) ?: ItemFacts()
        val meaning: CaptureMeaning get() = CaptureMeaning.of(stored, title)
    }

    private class Held(
        val key: String,
        var list: ClearList,
        val kind: String,
        val shared: Boolean,
        var items: List<ListItem> = emptyList(),
    )

    private class Filed(
        val item: ListItem,
        val thing: Thing,
        var list: String,
    )

    private class Offers(
        val ids: List<String>,
        val preselect: Boolean,
        val reasons: List<String>,
    )

    /** One account's lists and what this phone remembers of their filing. */
    private class Phone(
        val prefs: PreferenceStore,
        var account: String,
        specs: List<JsonObject>,
        var day: Int,
    ) {
        private var made = 0
        var lists: MutableList<Held> =
            specs
                .map { spec ->
                    val type = ListType.entries.firstOrNull { it.raw == spec.text("type") } ?: ListType.GENERAL
                    val list =
                        ClearList(
                            id = UUID.fromString(spec.text("id")),
                            name = spec.text("name")!!,
                            listType = type,
                            purpose = spec.text("purpose"),
                        )
                    Held(spec.text("key")!!, list, spec.text("kind") ?: "list", spec["shared"]?.jsonPrimitive?.booleanOrNull == true)
                }.toMutableList()
        val filed = HashMap<String, Filed>()

        init {
            for ((index, held) in lists.withIndex()) {
                held.items =
                    specs[index].texts("items").map { ListItem(id = newId(), name = it, createdAt = stamp()) }
            }
        }

        /** Nothing is kept in memory between two runs of the app: these are made anew each time, over what was stored. */
        val memory: FilingMemory get() = FilingMemory(prefs, account)

        fun held(key: String): Held? = lists.firstOrNull { it.key == key }

        private fun newId(): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(++made))

        /** Newest first is by when an item was made: one second apart, in the order they were made. */
        private fun stamp(): Instant = Instant.ofEpochSecond(1_700_000_000L + made)

        private fun destination(held: Held) = Destination(false, held.kind, held.list.id.toString())

        /** Where the review screen would offer to save [thing]: `InboxStore.saveModel`, with this phone's lists. */
        fun offers(thing: Thing): Offers {
            val memory = memory
            val model =
                saveModel(
                    InboxItemSave(UUID.randomUUID(), thing.title, null, thing.facts),
                    null,
                    lists.map {
                        DestinationContainer(
                            it.list.id.toString(),
                            it.list.name,
                            it.kind,
                            archived = it.list.isArchived,
                            shared = it.shared,
                        )
                    },
                    lists.map { it.list },
                    { list -> lists.first { it.list.id == list.id }.items },
                    account,
                    LocalDate.ofEpochDay(day.toLong()).toString(),
                    DestinationLearningState(),
                    InboxMeaningStore(prefs, account).state,
                    thing.belongs,
                    memory.rules.map { it.rule },
                    memory.chosen,
                    memory.keptUnder,
                )
            return Offers(model.suggestions.mapNotNull { it.id }, model.preselect, model.suggestions.map { it.reason })
        }

        /** The person saves [thing] to a list themselves: `InboxStore.noteItemChoice`, and the item appears in the list. */
        fun file(
            thing: Thing,
            key: String,
            label: String,
        ) {
            val held = held(key) ?: return
            val item = ListItem(id = newId(), name = thing.title, factsJson = thing.stored.stored, createdAt = stamp())
            memory.record(thing.meaning, item.id, destination(held), day, thing.belongs)
            held.items = listOf(item) + held.items
            filed[label] = Filed(item, thing, key)
        }

        /** The person takes a save back: `InboxStore.forgetChoice`, and the item leaves the list. */
        fun undo(label: String) {
            val was = filed.remove(label) ?: return
            val held = held(was.list) ?: return
            memory.forget(was.thing.meaning, was.item.id, destination(held))
            held.items = held.items.filterNot { it.id == was.item.id }
        }

        /** The person moves a saved item to another list, or ([back]) takes that move back with Undo. */
        fun move(
            label: String,
            key: String,
            back: Boolean = false,
        ) {
            val was = filed[label] ?: return
            val from = held(was.list) ?: return
            val to = held(key) ?: return
            from.items = from.items.filterNot { it.id == was.item.id }
            to.items = listOf(was.item) + to.items
            if (back) {
                memory.unmoved(was.thing.meaning, destination(from))
            } else {
                memory.moved(was.thing.meaning, was.item.id, destination(from), destination(to), day)
            }
            was.list = key
        }
    }

    private class Point(
        var first: Int = 0,
        var offered: Int = 0,
        var asked: Int = 0,
        var unusedFirst: Int = 0,
        var unusedAsked: Int = 0,
        val unusedNotes: MutableList<String> = mutableListOf(),
    )

    private class Curve(
        val person: String,
        val set: String,
        val points: MutableList<Point> = ArrayList(),
        var marked: Int = 0,
        var wrong: Int = 0,
    )

    private val all = Json.parseToJsonElement(IosSources.read("ClearlistTests/FilingLearningScenarios.json")).jsonObject
    private val checkpoints = all["checkpoints"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }
    private val floors = all["floors"]!!.jsonObject

    private fun curve(person: JsonObject): Curve {
        val key = person.text("key")!!
        val specs = person["lists"]!!.jsonArray.map { it.jsonObject }
        val prefs = InMemoryPreferenceStore()
        val phone = Phone(prefs, key, specs, person["startDay"]!!.jsonPrimitive.intOrNull!!)
        val things = person["things"]!!.jsonObject.mapValues { Thing(it.value.jsonObject) }
        val out = Curve(key, person.text("set")!!)

        fun id(list: String) = specs.first { it.text("key") == list }.text("id")!!

        fun measure() {
            val point = Point()
            for (probe in person["probes"]!!.jsonArray.map { it.jsonObject }) {
                val list = probe.text("list")!!
                val offers = phone.offers(things.getValue(probe.text("thing")!!))
                val unused = specs.first { it.text("key") == list }["used"]?.jsonPrimitive?.booleanOrNull == false
                point.asked += 1
                if (offers.ids.firstOrNull() == id(list)) point.first += 1
                if (id(list) in offers.ids) point.offered += 1
                if (unused) {
                    point.unusedAsked += 1
                    if (offers.ids.firstOrNull() == id(list)) point.unusedFirst += 1
                    val first = specs.firstOrNull { it.text("id") == offers.ids.firstOrNull() }?.text("key")
                    point.unusedNotes += "$key ${probe.text("thing")} for $list: ${first ?: "nothing"} first"
                }
            }
            out.points += point
        }
        val filings = person["filings"]!!.jsonArray.map { it.jsonObject }
        for ((n, filing) in filings.withIndex()) {
            if (n in checkpoints) measure()
            val thing = things.getValue(filing.text("thing")!!)
            // What the screen marked before the person chose: a mark for another list than things like this go to is a wrong one.
            val offers = phone.offers(thing)
            if (offers.preselect) {
                out.marked += 1
                if (offers.ids.firstOrNull() != id(filing.text("usual") ?: filing.text("list")!!)) out.wrong += 1
            }
            phone.file(thing, filing.text("list")!!, n.toString())
            phone.day += 2
        }
        if (filings.size in checkpoints) measure()
        return out
    }

    /** The table, one line a person, and one a set. Both phones print the same lines. */
    private fun table(curves: List<Curve>): List<String> {
        fun share(
            hits: Int,
            of: Int,
        ) = if (of == 0) 0 else (hits * 100 + of / 2) / of

        fun line(
            name: String,
            mine: List<Curve>,
        ): String {
            val cells =
                checkpoints.indices.map { i ->
                    "%3d".format(share(mine.sumOf { it.points[i].first }, mine.sumOf { it.points[i].asked }))
                }
            val last = checkpoints.size - 1
            val offered = share(mine.sumOf { it.points[last].offered }, mine.sumOf { it.points[last].asked })
            val unused =
                listOf(0, last).map { i ->
                    share(mine.sumOf { it.points[i].unusedFirst }, mine.sumOf { it.points[i].unusedAsked })
                }
            return "${name.padEnd(8).take(8)} | ${cells.joinToString(" ")} | offered ${"%3d".format(offered)}" +
                " | unused lists ${"%3d".format(unused[0])} -> ${"%3d".format(unused[1])}" +
                " | marked ${"%3d".format(mine.sumOf { it.marked })} wrong ${"%2d".format(mine.sumOf { it.wrong })}"
        }
        val lines = arrayListOf("right list first, % of probes, after ${checkpoints.joinToString(", ")} filings")
        for (set in listOf("tuning", "assert")) {
            val mine = curves.filter { it.set == set }
            lines += mine.map { line(it.person, listOf(it)) }
            lines += line(set.uppercase(), mine)
        }
        return lines
    }

    private fun run(case: JsonObject): List<String> {
        val name = case.text("name")!!
        val specs = case["lists"]!!.jsonArray.map { it.jsonObject }
        val prefs = InMemoryPreferenceStore()
        val phone = Phone(prefs, "me", specs, 20_454)
        val failures = ArrayList<String>()

        fun id(key: String) = specs.firstOrNull { it.text("key") == key }?.text("id") ?: key
        for (step in case["steps"]!!.jsonArray.map { it.jsonObject }) {
            fun fail(what: String) {
                failures += "$name: ${step.text("label") ?: step.text("op")}: $what"
            }
            val thing = (step["thing"] as? JsonObject)?.let(::Thing)
            when (step.text("op")) {
                "file" -> {
                    phone.file(thing!!, step.text("list")!!, step.text("id")!!)
                    phone.day += 2
                }
                "undo" -> phone.undo(step.text("filing")!!)
                "move" -> phone.move(step.text("filing")!!, step.text("to")!!)
                "unmove" -> phone.move(step.text("filing")!!, step.text("to")!!, back = true)
                "expectNoRule" ->
                    if (phone.memory.learned(phone.day).any {
                            it.choice.id == id(step.text("list")!!)
                        }
                    ) {
                        fail("a habit for ${step.text("list")} is still in force")
                    }
                "rename" -> phone.held(step.text("list")!!)?.let { it.list = it.list.copy(name = step.text("name")!!) }
                "archive" ->
                    phone.held(step.text("list")!!)?.let {
                        it.list =
                            it.list.copy(isArchived = step["archived"]!!.jsonPrimitive.booleanOrNull!!)
                    }
                "delete" -> phone.lists.removeAll { it.key == step.text("list") }
                "days" -> phone.day += step["n"]!!.jsonPrimitive.intOrNull!!
                // The phone keeps nothing of this in memory: every read above is made anew from what was stored.
                "relaunch" -> Unit
                "clear" -> phone.memory.forgetLearning()
                "signOut" -> removeAccountNotes(phone.account, prefs)
                "account" -> phone.account = step.text("key")!!
                "writeRule" ->
                    phone.held(step.text("list")!!)?.let {
                        phone.memory.write(step.text("words")!!, Destination(false, it.kind, it.list.id.toString()))
                    }
                "expectEmpty" -> {
                    if (step["learned"]?.jsonPrimitive?.booleanOrNull == true &&
                        phone.memory.learned(phone.day).isNotEmpty()
                    ) {
                        fail("something learned is still in force")
                    }
                    if (step["chosen"]?.jsonPrimitive?.booleanOrNull == true &&
                        (phone.memory.chosen.isNotEmpty() || phone.memory.keptUnder.isNotEmpty())
                    ) {
                        fail("a choice is still remembered")
                    }
                    if (step["stored"]?.jsonPrimitive?.booleanOrNull == true &&
                        prefs.keys("clearlist.").any { it.endsWith(".${phone.account}") }
                    ) {
                        fail("something is still stored")
                    }
                }
                "expect" -> {
                    val offers = phone.offers(thing!!)
                    if ("first" in step) {
                        val want = (step["first"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.let(::id)
                        if (offers.ids.firstOrNull() !=
                            want
                        ) {
                            fail("first is ${offers.ids.firstOrNull() ?: "nothing"}, not ${want ?: "nothing"}")
                        }
                    }
                    step["preselect"]?.jsonPrimitive?.booleanOrNull?.let { if (offers.preselect != it) fail("marked: ${offers.preselect}") }
                    for (key in step.texts("offered")) if (id(key) !in offers.ids) fail("$key isn't offered")
                    for (key in step.texts("absent")) if (id(key) in offers.ids) fail("$key is offered")
                    step.text("reason")?.let {
                        if (offers.reasons.firstOrNull() !=
                            it
                        ) {
                            fail("the reason is ${offers.reasons.firstOrNull() ?: "none"}")
                        }
                    }
                }
                else -> fail("an op this test doesn't know")
            }
        }
        return failures
    }

    @Test
    fun `each single behaviour of learning holds, through the phone's own storage`() {
        val failures = all["cases"]!!.jsonArray.flatMap { run(it.jsonObject) }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun `the right list comes first more often as a person files, and never by a wrong mark`() {
        val curves = all["people"]!!.jsonArray.map { curve(it.jsonObject) }
        val lines = table(curves)
        println(lines.joinToString("\n"))
        val failures = ArrayList<String>()
        // The floors are measured on the `assert` people only.
        val held = curves.filter { it.set == "assert" }

        fun share(i: Int) = held.sumOf { it.points[i].first } * 100 / maxOf(1, held.sumOf { it.points[i].asked })
        for ((i, checkpoint) in checkpoints.withIndex()) {
            val least = (floors["first"] as? JsonObject)?.get(checkpoint.toString())?.jsonPrimitive?.intOrNull
            if (least != null &&
                share(i) < least
            ) {
                failures +=
                    "after $checkpoint filings the right list is first for ${share(i)}%, under the floor of $least%"
            }
            if (i > 0 &&
                share(i) + 2 < share(i - 1)
            ) {
                failures +=
                    "it got worse between ${checkpoints[i - 1]} and $checkpoint filings: ${share(i - 1)}% to ${share(i)}%"
            }
        }
        val last = checkpoints.size - 1
        floors["gain"]?.jsonPrimitive?.intOrNull?.let {
            if (share(last) - share(0) <
                it
            ) {
                failures += "learning gained ${share(last) - share(0)} points, under $it"
            }
        }
        val unused = listOf(0, last).map { i -> held.sumOf { it.points[i].unusedFirst } }
        if (unused[1] < unused[0]) {
            failures += "lists nobody used got worse: ${unused[0]} right at first, ${unused[1]} at the end: " +
                held
                    .flatMap { c ->
                        c.points[last].unusedNotes.filterIndexed { i, note -> note != c.points[0].unusedNotes[i] }
                    }.joinToString("; ")
        }
        val marked = held.sumOf { it.marked }
        val wrong = held.sumOf { it.wrong }
        floors["wrongMarks"]?.jsonPrimitive?.intOrNull?.let { if (wrong > it) failures += "$wrong wrong marks, over $it" }
        floors["wrongMarksPerHundred"]?.jsonPrimitive?.intOrNull?.let {
            if (wrong * 100 >
                it * maxOf(1, marked)
            ) {
                failures += "$wrong of $marked marks were wrong, over $it in a hundred"
            }
        }
        (floors["exact"] as? JsonArray)?.let { exact ->
            assertEquals(
                exact
                    .map {
                        it.jsonPrimitive.content
                    }.joinToString("\n"),
                lines.joinToString("\n"),
                "the curve isn't the one written down: both phones must print the same",
            )
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private companion object {
        fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun JsonObject.texts(key: String): List<String> =
            (this[key] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            }
    }
}

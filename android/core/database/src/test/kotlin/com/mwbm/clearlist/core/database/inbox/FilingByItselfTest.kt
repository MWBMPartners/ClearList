package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.FilingLearned
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.FiledThing
import com.mwbm.clearlist.core.featureslogic.FilingPatterns
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

/**
 * The inbox learning where things go from the person's own filing, offering to do it, and doing it after a yes: iOS
 * `FilingByItselfTests`, under the same names, against the fake server of [InboxDestinationTest].
 */
@RunWith(AndroidJUnit4::class)
class FilingByItselfTest {
    private val host = InboxDestinationTest()

    @After
    fun close() = host.close()

    private class Run(
        val rig: InboxDestinationTest.Rig,
        val summer: ClearList,
        val gym: ClearList,
    ) {
        private val shops =
            mapOf("Abercrombie & Fitch" to "abercrombie.com", "Nike" to "nike.com", "Lakeland" to "lakeland.co.uk")
        private val names =
            listOf("Graphic", "Heavyweight", "Striped", "Vintage", "Soft", "Long", "Boxy", "Ribbed", "Plain", "Slub")

        fun link(
            n: Int,
            thing: String = "T-Shirt",
            shop: String = "Abercrombie & Fitch",
        ): UUID =
            rig.server
                .add(
                    "list.add_link",
                    obj(
                        "new_ids" to obj("item" to text(UUID.randomUUID().toString())),
                        "url" to text("https://www.${shops.getValue(shop)}/p/${thing.lowercase()}-$n"),
                        "title" to text("${names[n % 10]} $thing | $shop"),
                    ),
                ).id

        fun at(list: ClearList) = Destination(false, "list", list.id.toString())

        fun state(id: UUID) =
            rig.server.rows
                .getValue(id.toString())
                .state

        /** Sent and put on [list] by the person, one after another. */
        suspend fun put(
            numbers: IntRange,
            list: ClearList,
            shop: String = "Abercrombie & Fitch",
        ) {
            for (n in numbers) {
                val id = link(n, shop = shop)
                rig.store.refresh()
                assertTrue(rig.store.choose(rig.action(id), at(list)) is InboxChoiceOutcome.Done)
            }
        }

        suspend fun agreed() {
            put(0..4, summer)
            rig.store.answer(offer(), yes = true)
        }

        fun offer() = rig.store.state.value.offer!!

        val memory get() = rig.store.filing().byItself

        suspend fun count(list: ClearList) = rig.itemsOf(list).size
    }

    private fun inbox(body: suspend Run.() -> Unit) =
        runTest {
            val rig = host.Rig(this)
            Run(rig, rig.list("Summer"), rig.list("Gym")).body()
        }

    @Test
    fun fiveInARowAreOfferedAndFiledByThemselvesAfterAYes() =
        inbox {
            for (n in 0..3) {
                put(n..n, summer)
                put(n..n, gym, "Nike")
            }
            assertNull(rig.store.state.value.offer)
            val fifth = link(4)
            rig.store.refresh()
            val model = rig.store.choiceModel(rig.action(fifth))
            val first = model.suggestions.first()
            assertEquals("pattern", first.reason)
            assertEquals(summer.id.toString(), first.id)
            assertTrue(model.preselect)
            assertEquals(4, first.count)
            assertEquals(listOf("T-Shirt from Abercrombie & Fitch"), first.words)
            // The fifth, straight after the tap.
            rig.store.choose(rig.action(fifth), at(summer))
            val offer = offer()
            assertEquals("T-Shirt from Abercrombie & Fitch", offer.about)
            assertEquals("Summer", offer.list)
            assertEquals(5, offer.found.run)
            assertEquals(false, offer.shared)

            // Nothing is filed before the yes. After it what waits goes too, and only what fits.
            val tee = link(6)
            val nike = link(7, shop = "Nike")
            val kettle = link(8, "Kettle", "Lakeland")
            rig.store.refresh()
            assertEquals("proposed", state(tee))
            rig.store.answer(offer, yes = true)
            assertEquals(listOf("applied", "proposed", "proposed"), listOf(tee, nike, kettle).map(::state))
            assertEquals(6, count(summer))
            assertNull(rig.store.state.value.offer)
            assertNotNull(rig.store.state.value.filed)
            val row =
                rig.store.state.value.rows
                    .single { row -> row.actions.any { it.policy == JsonPrimitive("auto") } }
            assertEquals(tee.toString(), row.actions.first().id)
            assertEquals(offer.about, rig.store.filedAbout(row))
            // It taught nothing: only what the person did counts.
            rig.store.refresh()
            assertEquals(9, memory.placed?.size)
        }

    @Test
    fun oneCorrectionAndItAsksAgain() =
        inbox {
            agreed()
            val first = link(5)
            rig.store.refresh()
            assertEquals("applied", state(first))
            rig.store.undo(rig.action(first))
            assertEquals(emptyList<Any>(), memory.agreed)
            val next = link(6)
            rig.store.refresh()
            assertEquals("proposed", state(next))
            assertNull(rig.store.state.value.offer)
        }

    @Test
    fun movingOneToAnotherListIsACorrectionToo() =
        inbox {
            agreed()
            val first = link(5)
            rig.store.refresh()
            val item: ListItem = rig.itemsOf(summer).first { it.name.startsWith("Long") }
            assertEquals("applied", state(first))
            rig.phone.lists.edit(summer.key) { deleteItem(item.id) }
            rig.phone.lists.edit(gym.key) { saveItem(item) }
            val next = link(6)
            rig.store.refresh()
            assertEquals(emptyList<Any>(), memory.agreed)
            assertEquals("proposed", state(next))
        }

    /** Not Now, "Always ask", a list others joined since, one the server wants looked at and something started elsewhere. */
    @Test
    fun whatIsNotSureIsAsked() =
        inbox {
            put(0..4, summer)
            rig.store.answer(offer(), yes = false)
            assertNull(rig.store.state.value.offer)
            assertNull(memory.agreed)
            put(5..9, summer)
            rig.store.answer(offer(), yes = true)

            rig.server.levels = """[{"type":"link","level":"ask","can_file":false}]"""
            val id = link(11)
            val row =
                rig.server.rows
                    .getValue(id.toString())

            suspend fun stays(why: String) {
                rig.store.refresh()
                assertEquals(why, "proposed", row.state)
            }
            stays("Always ask")
            rig.server.levels = "[]"
            row.match = Json.parseToJsonElement("""{"policy_reasons":["possible_duplicate"]}""").jsonObject
            row.version += 1
            stays("the server wants it looked at")
            row.match = null
            row.version += 1
            rig.phone.lists.edit(summer.key) { saveList(it.copy(isArchived = true)) }
            stays("the list is archived")
            rig.phone.lists.edit(summer.key) { saveList(it.copy(isArchived = false, isSharedRemotely = true)) }
            stays("the yes was for a list only this person sees")
            rig.phone.lists.edit(summer.key) { saveList(it.copy(isSharedRemotely = false)) }
            rig.v2 = false
            stays("V2 is off")
            rig.v2 = true
            // Offline when it was to be filed, it goes the next time.
            rig.server.failures["inbox_choose"] = IOException("offline")
            stays("offline")
            rig.store.refresh()
            assertEquals("applied", row.state)
            assertEquals(11, count(summer))
        }

    @Test
    fun forgettingStopsItAndNothingOldIsLearnedAgain() =
        inbox {
            agreed()
            rig.store.forgetLearning()
            val id = link(5)
            rig.store.refresh()
            val model = rig.store.choiceModel(rig.action(id))
            assertEquals("proposed", state(id))
            assertNull(rig.store.state.value.offer)
            assertTrue(model.suggestions.none { it.reason == "pattern" })
            assertNull(memory.placed)
        }

    /** The same from a photo: what the reading says it is, who makes it and what it would be kept under. */
    @Test
    fun aPhotoTeachesTheSameWay() =
        inbox {
            fun photo(
                title: String,
                maker: String,
            ): UUID =
                rig.server
                    .add(
                        "item.save",
                        Json
                            .parseToJsonElement(
                                """
                                {"new_ids":{"item":"${UUID.randomUUID()}"},"title":"$title",
                                 "facts":{"v":1,"type":"trainers","concepts":["shoes"],
                                  "fields":[{"id":"f1","label":"Brand","kind":"text","text":"$maker","basis":"printed"}]}}
                                """,
                            ).jsonObject,
                    ).id
            for (title in listOf("Red pair", "Blue pair", "Canvas pair", "High pair", "Low pair")) {
                val id = photo(title, "Marlow")
                rig.store.refresh()
                rig.store.choose(rig.action(id), at(gym))
            }
            assertEquals("Trainers from Marlow", offer().about)
            rig.store.answer(offer(), yes = true)
            val same = photo("White pair", "Marlow")
            val other = photo("White pair", "Hatch")
            rig.store.refresh()
            assertEquals("applied", state(same))
            assertEquals("proposed", state(other))
            assertEquals(6, count(gym))
        }

    /** What is kept on the phone (iOS `FilingPatternTests`, "What is remembered"). */
    @Test
    fun forgottenAndOldestThingsDontComeBackAsNew() =
        inbox {
            fun standings(count: Int) = (0 until count).map { FilingLearned.Standing("$it", "list:a", "2026-12-%06d".format(it)) }

            fun shirt(id: String) = FiledThing("T-Shirt", "clothes", listOf("Abercrombie & Fitch"), words = listOf("shirt$id"))
            val full = FilingLearned().look(standings(320), ::shirt)
            assertEquals(FilingPatterns.MOST, full.placed?.size)
            assertEquals("20", full.placed?.first()?.id)
            assertEquals(full, full.look(standings(320), ::shirt))

            val emptied = FilingLearned(placedSince = "2026-12-18T09:30:00Z")
            assertNull(emptied.look(standings(5), ::shirt).placed)
            val later = listOf(FilingLearned.Standing("9", "list:a", "2999"))
            assertEquals(1, emptied.look(later, ::shirt).placed?.size)

            // Not Now asks again after five more, and never because of one they want to be asked about.
            var memory = FilingLearned().look(standings(5), ::shirt)
            memory = memory.decline(memory.offer()!!)
            memory = memory.look(standings(9), ::shirt)
            assertNull(memory.offer())
            memory = memory.look(standings(10), ::shirt)
            assertEquals(10, memory.offer()?.run)
            assertNull(memory.offer { true })
        }
}

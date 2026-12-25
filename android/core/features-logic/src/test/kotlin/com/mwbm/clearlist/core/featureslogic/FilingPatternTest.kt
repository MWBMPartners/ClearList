package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What things are and what a person's filing has in common, on the file iOS's FilingPatternTests checks itself against. */
class FilingPatternTest {
    @Serializable
    private data class Vectors(
        val links: List<Link>,
        val readings: List<Reading>,
        val names: List<Names>,
        val runs: List<Run>,
        val places: List<Place>,
        val words: List<Words>,
    )

    @Serializable
    private data class Link(
        val title: String,
        val url: String,
        val thing: FiledThing,
    )

    @Serializable
    private data class Field(
        val label: String,
        val text: String,
    )

    @Serializable
    private data class Reading(
        val title: String? = null,
        val type: String? = null,
        val concepts: List<String>,
        val belongs: List<String>,
        val fields: List<Field> = emptyList(),
        val provider: String? = null,
        val thing: FiledThing,
    )

    @Serializable
    private data class Names(
        val names: List<String>,
        val thing: FiledThing,
    )

    @Serializable
    private data class Placed(
        val link: Int? = null,
        val reading: Int? = null,
        val place: String,
    )

    @Serializable
    private data class Run(
        val name: String,
        val placed: List<Placed>,
        val found: List<FilingPatterns.Found?>,
        val hints: List<FilingPatterns.Found?>,
    )

    @Serializable
    private data class Place(
        val name: String,
        val run: Int,
        val agreed: List<AgreedPattern>,
        val thing: Placed,
        val rule: String? = null,
    )

    @Serializable
    private data class Words(
        val pattern: FilingPattern,
        val words: String,
    )

    private val all = JSON.decodeFromString<Vectors>(IosSources.read("../supabase/tests/filing-pattern-vectors.json"))
    private val kinds =
        ThingKinds(
            IosSources.read("../android/core/designsystem/src/main/assets/kinds.txt"),
            ItemIconLibrary(IosSources.read("../android/core/designsystem/src/main/assets/item-icons.txt")),
        )

    private fun thing(one: Placed) = one.link?.let { all.links[it].thing } ?: all.readings[one.reading!!].thing

    private fun placed(run: Run) = run.placed.mapIndexed { index, one -> PlacedThing("$index", thing(one), one.place) }

    @Test
    fun bothPhonesShipTheSameKinds() {
        assertEquals(
            IosSources.read("Clearlist/kinds.txt"),
            IosSources.read("../android/core/designsystem/src/main/assets/kinds.txt"),
        )
    }

    @Test
    fun aThingIsKnownByItsPageItsReadingOrTheRestOfTheList() {
        assertTrue(kinds.labels.size == 33 && all.links.size > 100)
        val wrong =
            all.links.mapNotNull { one ->
                kinds.thing(one.title, one.url).takeIf { it != one.thing }?.let { "${one.title} ${one.url}: $it != ${one.thing}" }
            } +
                all.readings.mapNotNull { one ->
                    val fields = one.fields.map { it.label to it.text }
                    kinds
                        .thing(one.title, one.type, one.concepts, one.belongs, fields, one.provider)
                        .takeIf { it != one.thing }
                        ?.let { "${one.title}: $it != ${one.thing}" }
                } +
                all.names.mapNotNull { one -> kinds.thing(one.names).takeIf { it != one.thing }?.let { "${one.names}: $it" } } +
                all.words.mapNotNull { one ->
                    one.pattern
                        .words(kinds)
                        .takeIf { it != one.words }
                        ?.let { "${one.words}: $it" }
                }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun aPatternIsAsNarrowAsWhatItWasLearnedFrom() {
        val wrong = mutableListOf<String>()
        for (run in all.runs) {
            val placed = placed(run)
            placed.forEachIndexed { index, one ->
                val so = placed.take(index + 1)
                val found = FilingPatterns.found(one.thing, so, FilingPatterns.ENOUGH)
                val hint = FilingPatterns.found(one.thing, so, FilingPatterns.HINT)
                if (found != run.found[index] || hint != run.hints[index]) wrong += "${run.name} $index: $found, $hint"
            }
        }
        for (one in all.places) {
            val rule = FilingPatterns.place(thing(one.thing), one.agreed, placed(all.runs[one.run]))?.id
            if (rule != one.rule) wrong += "${one.name}: $rule"
        }
        assertEquals(emptyList(), wrong)
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

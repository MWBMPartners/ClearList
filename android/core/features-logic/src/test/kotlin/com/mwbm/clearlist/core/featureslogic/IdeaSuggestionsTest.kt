package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ports of iOS IdeaSuggestionsTests (ClearlistTests/IdeaSuggestionsTests.swift, same names): the ideas offered above a
 * day's add bar (F2 §3.2). The folding is a text operation, so these pin its answers for the JVM and ART alike.
 */
class IdeaSuggestionsTest {
    private data class Idea(
        val name: String,
        val crossedOut: Boolean = false,
    )

    private fun pick(
        query: String,
        ideas: List<Idea>,
        limit: Int = IdeaSuggestions.LIMIT,
    ): List<String> = IdeaSuggestions.pick(query, ideas, { it.name }, { it.crossedOut }, limit).map { it.name }

    private val ideas =
        listOf(
            Idea("Colosseum"),
            Idea("Trevi Fountain"),
            Idea("Pantheon"),
            Idea("Café Greco"),
            Idea("Roman Forum"),
        )

    @Test
    fun anEmptyQueryTakesTheFirstThreeInOrder() {
        assertEquals(listOf("Colosseum", "Trevi Fountain", "Pantheon"), pick("", ideas))
        assertEquals(listOf("Colosseum", "Trevi Fountain", "Pantheon"), pick("   ", ideas))
    }

    @Test
    fun wordPrefixBeforeContains() {
        val list = listOf(Idea("Palazzo Altemps"), Idea("Tempio di Adriano"), Idea("Gelato"))
        // "tem": Altemps only contains it, Tempio starts with it, so Tempio comes first.
        assertEquals(listOf("Tempio di Adriano", "Palazzo Altemps"), pick("tem", list))
        // A later word counts as a word start: "fou" finds "Trevi Fountain".
        assertEquals(listOf("Trevi Fountain"), pick("fou", ideas))
        // After punctuation is a word start too; after a letter or a digit isn't.
        assertEquals(
            listOf("St-Peter", "Peter3", "Copeter"),
            pick("peter", listOf(Idea("Copeter"), Idea("St-Peter"), Idea("Peter3"))),
        )
    }

    @Test
    fun accentsAndCaseFolded() {
        assertEquals(listOf("Café Greco"), pick("cafe", ideas))
        assertEquals(listOf("Café Greco"), pick("CAFÉ", ideas))
        assertEquals("cafe greco", IdeaSuggestions.fold("Café Greco"))
        // A decomposed é (e + U+0301) folds the same as a composed one.
        assertEquals("cafe", IdeaSuggestions.fold("Café"))
        assertEquals("munchen", IdeaSuggestions.fold("MÜNCHEN"))
        // The dotted capital I loses its dot (a combining mark after decomposition) without a Turkish locale's rules.
        assertEquals("istanbul", IdeaSuggestions.fold("İstanbul"))
    }

    @Test
    fun crossedOutNeverShows() {
        val list = listOf(Idea("Colosseum", crossedOut = true), Idea("Pantheon"), Idea("Colonna"))
        assertEquals(listOf("Pantheon", "Colonna"), pick("", list))
        assertEquals(listOf("Colonna"), pick("col", list))
        // The plan overload reads ListItem.isCrossedOut.
        val plans =
            listOf(
                ListItem(name = "Colosseum", crossedOutAt = Instant.EPOCH),
                ListItem(name = "Colonna"),
            )
        assertEquals(listOf("Colonna"), IdeaSuggestions.pick("co", plans).map { it.name })
    }

    @Test
    fun theLimit() {
        val many = (1..6).map { Idea("Museum $it") }
        assertEquals(3, pick("museum", many).size)
        assertEquals(listOf("Museum 1"), pick("museum", many, limit = 1))
        assertTrue(pick("museum", many, limit = 0).isEmpty())
    }

    @Test
    fun noMatch() {
        assertTrue(pick("zzz", ideas).isEmpty())
        assertTrue(pick("", emptyList()).isEmpty())
    }

    @Test
    fun theQueryIsTheParsersName() {
        assertEquals(IdeaSuggestions.Typed("colos", 630), IdeaSuggestions.typed("10:30 colos", Locale.UK))
        assertEquals(IdeaSuggestions.Typed("Colosseum", null), IdeaSuggestions.typed("Colosseum", Locale.UK))
        assertEquals(IdeaSuggestions.Typed("", null), IdeaSuggestions.typed("", Locale.UK))
        assertEquals(IdeaSuggestions.Typed("", null), IdeaSuggestions.typed("   ", Locale.UK))
    }

    @Test
    fun aTimeAloneSearchesForNothingAndKeepsItsTime() {
        assertEquals(IdeaSuggestions.Typed("", 630), IdeaSuggestions.typed("10:30", Locale.UK))
        assertEquals(IdeaSuggestions.Typed("", 630), IdeaSuggestions.typed("10:30 ", Locale.UK))
        assertEquals(IdeaSuggestions.Typed("", 1140), IdeaSuggestions.typed("7PM", Locale.US))
        // A number that isn't a time stays a name.
        assertEquals(IdeaSuggestions.Typed("99", null), IdeaSuggestions.typed("99", Locale.UK))
    }

    @Test
    fun theChipReadsAsAnAction() {
        assertEquals("Plan Colosseum on Tue 16 Jun", TripText.planIdeaOn("Colosseum", "2026-06-16", Locale.UK))
    }
}

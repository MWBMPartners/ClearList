package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the general reading leaves open (API_CONTRACT §19.1). iOS: `ReadingsShownTests.swift`. */
class ReadingsShownTest {
    private fun facts(json: String) = (ItemFacts.read(json) as ItemFacts.Reading.Facts).facts

    private val ambiguous =
        """{"v":1,"dates":[{"id":"d1","role":"starts","basis":"guessed","start":"2027-04-03","or":{"start":"2027-03-04"}}]}"""

    @Test
    fun `one tap takes either reading and nothing acts before it`() {
        val read = facts(ambiguous)
        val builtIn = listOf(ItemDetailsLayout.BuiltIn(ItemDetailsLayout.Slot.DATE, "Due", null))
        // Nor does it go to the item's own date, which reminds.
        assertEquals(listOf(null), ItemDetailsLayout.offer(read, ItemFacts(), builtIn).map { it.slot })
        for (other in listOf(false, true)) {
            val chosen = read.choose("dates:d1", other)!!
            val date = chosen.dates.single()
            assertEquals(if (other) "2027-03-04" else "2027-04-03", date.date.start)
            assertEquals(ItemFacts.Basis.YOU, date.basis)
            assertNull(date.extra["or"])
        }
    }

    @Test
    fun `a guess with no second reading asks about the weekday`() {
        val read = facts("""{"v":1,"dates":[{"id":"d1","role":"starts","basis":"guessed","start":"2027-04-03"}]}""")
        assertTrue(ItemFacts.isDoubtful(read.dates.single()))
        assertTrue(!ItemFacts.isDoubtful(facts(ambiguous).dates.single()))
    }

    @Test
    fun `a price offers only what its sign can mean`() {
        // CurrencyOfferVectors.json, which iOS runs too.
        val cases = VectorCases.read("CurrencyOfferVectors.json")
        assertTrue(cases.size >= 7)
        for (case in cases) {
            val text = case.getValue("text").jsonPrimitive.content
            val amount = case.getValue("amount").jsonPrimitive.content
            val read =
                facts(
                    """{"v":1,"fields":[{"id":"f1","label":"Price","kind":"text","text":"$text","amount":"$amount","basis":"printed"}]}""",
                )
            val offers =
                currencyOffers(read.fields.single(), case.getValue("own").jsonPrimitive.content)
                    .map { "${it.currency} ${it.minor}" + (it.per?.let { per -> " /$per" } ?: "") }
            assertEquals(case.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, offers, case.toString())
        }
    }

    @Test
    fun `choosing a currency makes it money and stops asking`() {
        val read =
            facts(
                """{"v":1,"fields":[{"id":"f1","label":"Fee","kind":"text","text":"${'$'}8.40","amount":"8.40","basis":"printed","said":"Fee ${'$'}8.40"}]}""",
            )
        val chosen = read.setField("Fee", ItemFacts.Value.Money(840, "NZD", null), "f1")!!
        assertTrue(currencyOffers(chosen.fields.single(), "NZD").isEmpty())
        assertNull(chosen.fields.single().extra["amount"])
        assertEquals("Fee \$8.40", chosen.fields.single().said)
    }
}

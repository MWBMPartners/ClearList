package com.mwbm.clearlist.core.featureslogic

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
    fun `a price offers the person's currency and the ones its sign can mean`() {
        fun offers(
            text: String,
            amount: String,
            own: String,
        ): List<String> {
            val read =
                facts("""{"v":1,"fields":[{"id":"f1","label":"Price","kind":"text","text":"$text","amount":"$amount","basis":"printed"}]}""")
            return currencyOffers(read.fields.single(), own).map { "${it.currency} ${it.minor}" + (it.per?.let { per -> " /$per" } ?: "") }
        }
        assertEquals(
            listOf("GBP", "USD", "CAD", "AUD", "NZD", "HKD", "SGD", "MXN").map { "$it 1250 /hour" },
            offers("\$12.50 / hour", "12.50", "GBP"),
        )
        assertEquals(listOf("GBP 840", "CNY 840"), offers("¥8.40", "8.40", "GBP"))
        assertEquals(listOf("NOK 25000", "SEK 25000", "DKK 25000", "ISK 250"), offers("250 kr", "250", "NOK"))
        assertEquals(listOf("EUR 1250"), offers("12.50", "12.50", "EUR"))
    }

    @Test
    fun `choosing a currency makes it money and stops asking`() {
        val read =
            facts(
                """{"v":1,"fields":[{"id":"f1","label":"Fee","kind":"text","text":"${'$'}8.40","amount":"8.40","basis":"printed","said":"Fee ${'$'}8.40"}]}""",
            )
        val chosen = read.setField("Fee", ItemFacts.Value.Money(840, "NZD", null), "f1")!!
        assertTrue(currencyOffers(chosen.fields.single(), "GBP").isEmpty())
        assertNull(chosen.fields.single().extra["amount"])
        assertEquals("Fee \$8.40", chosen.fields.single().said)
    }
}

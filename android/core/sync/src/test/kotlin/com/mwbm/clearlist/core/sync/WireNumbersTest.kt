package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Amounts go over the wire as `Double.toString` writes them (kotlinx.serialization), and Android's `Double.toString`
 * is older code than the JDK's. Every amount a person can type must still read as typed, on both
 * (`:compat:device` runs this on ART).
 */
class WireNumbersTest {
    @Test
    fun `every penny amount goes over the wire as written`() {
        val wrong = mutableListOf<String>()

        fun check(pennies: Long) {
            val amount = pennies / 100.0
            val text = JsonPrimitive(amount).content
            if (BigDecimal(text).compareTo(BigDecimal.valueOf(pennies, 2)) != 0 || text.toDouble() != amount) wrong += "$pennies: $text"
        }
        // Every amount up to £2,000, then a spread up to the largest the server takes.
        for (pennies in 0L..200_000L) check(pennies)
        val largest = BigDecimal.valueOf(ServerBounds.MAX_AMOUNT).movePointRight(2).toLong()
        for (pennies in largest downTo 200_000L step 7_919L) check(pennies)
        check(largest)
        assertEquals(emptyList(), wrong.take(20))
    }

    @Test
    fun `quantities in steps of a thousandth go over the wire as written`() {
        val wrong =
            (0L..100_000L).filter { thousandths ->
                BigDecimal(JsonPrimitive(thousandths / 1000.0).content).compareTo(BigDecimal.valueOf(thousandths, 3)) != 0
            }
        assertEquals(emptyList(), wrong.take(20))
    }
}

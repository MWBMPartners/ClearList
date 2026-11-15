package com.mwbm.clearlist.core.common

import java.util.Currency
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** iOS `Round2ShoppingTests.lookupCacheIsSafeUnderConcurrentUse`: [CurrencyFormat]'s per-code caches, read from many threads at once. */
class CurrencyFormatConcurrencyTest {
    @Test
    fun lookupCacheIsSafeUnderConcurrentUse() {
        val codes = listOf("GBP", "EUR", "USD", "JPY", "CHF", "SEK", "CAD")
        val seen = ConcurrentHashMap<String, MutableSet<Pair<String, Int>>>()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val failures =
            java.util.concurrent.atomic
                .AtomicInteger()
        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                ready.await()
                for (index in worker * 250 until (worker + 1) * 250) {
                    val code = codes[index % codes.size]
                    try {
                        val value = CurrencyFormat.symbol(code, Locale.UK) to CurrencyFormat.fractionDigits(code)
                        seen.getOrPut(code) { ConcurrentHashMap.newKeySet() } += value
                    } catch (_: Throwable) {
                        failures.incrementAndGet()
                    }
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        // Every reader got its key's value; nothing crashed or mixed keys up.
        assertEquals(0, failures.get())
        for (code in codes) {
            assertEquals(1, seen.getValue(code).size, "one answer for $code: ${seen[code]}")
            assertEquals(Currency.getInstance(code).defaultFractionDigits.coerceIn(0, 4), seen.getValue(code).single().second)
        }
    }
}

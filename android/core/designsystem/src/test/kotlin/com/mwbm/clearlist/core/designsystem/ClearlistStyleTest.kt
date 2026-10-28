package com.mwbm.clearlist.core.designsystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The five styles (iOS `AppStyle`, UtilitiesStyle.swift:20-70). */
@RunWith(AndroidJUnit4::class)
class ClearlistStyleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Port of StyleTests `everyStyleHasItsTheme`. */
    @Test
    fun `every style has its theme`() {
        assertEquals(listOf("native", "ledger", "tint", "soft", "compact"), ClearlistStyle.entries.map { it.raw })
        for (style in ClearlistStyle.entries) {
            assertEquals(style, ClearlistTokens.of(style, false).style)
            assertEquals(style, ClearlistTokens.of(style, true).style)
        }
        assertEquals(
            listOf(ClearlistStyle.NATIVE),
            ClearlistStyle.entries.filter { ClearlistTokens.of(it, false).metrics.usesSystemTabBar },
        )
    }

    @Test
    fun `names and summaries are the iOS words`() {
        assertEquals(
            listOf(
                "Native" to "Familiar iOS lists",
                "Ledger" to "Black and white, editorial",
                "Tint" to "Every list in its own colour",
                "Soft" to "Warm, rounded cards",
                "Compact" to "Dense, more on screen",
            ),
            ClearlistStyle.entries.map { context.getString(it.displayName) to context.getString(it.summary) },
        )
    }

    @Test
    fun `a saved style reads back, anything else is native`() {
        for (style in ClearlistStyle.entries) assertEquals(style, ClearlistStyle.fromRaw(style.raw))
        assertEquals(ClearlistStyle.NATIVE, ClearlistStyle.fromRaw(null))
        assertEquals(ClearlistStyle.NATIVE, ClearlistStyle.fromRaw("Ledger"))
        assertEquals(ClearlistStyle.NATIVE, ClearlistStyle.fromRaw("glass"))
    }
}

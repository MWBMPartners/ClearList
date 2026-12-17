package com.mwbm.clearlist.feature.analytics

import com.mwbm.clearlist.core.model.NutriScore
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Nutri-Score bar in words (fresh look 2, FL2-S11; iOS `AnalyticsView.nutriScoreSpoken`). */
class NutriScoreSharesTest {
    @Test
    fun `every score with a share is named with its whole percent, A to E`() {
        val shares = nutriScoreShares(mapOf(NutriScore.E to 1, NutriScore.A to 4, NutriScore.C to 2, NutriScore.B to 3))
        assertEquals(listOf(NutriScore.A to 40, NutriScore.B to 30, NutriScore.C to 20, NutriScore.E to 10), shares)
    }

    @Test
    fun `scores with none are left out, and nothing at all says nothing`() {
        assertEquals(listOf(NutriScore.D to 100), nutriScoreShares(mapOf(NutriScore.D to 1, NutriScore.A to 0)))
        assertEquals(emptyList<Pair<NutriScore, Int>>(), nutriScoreShares(emptyMap()))
    }

    @Test
    fun `the bar's own total counts scores the bar doesn't draw`() {
        // As the bar does: a score of unknown fills no part, but the others' shares are of the whole.
        assertEquals(listOf(NutriScore.A to 50), nutriScoreShares(mapOf(NutriScore.A to 1, NutriScore.UNKNOWN to 1)))
    }

    @Test
    fun `the Nutri-Score bar is spoken with every share`() {
        val say = { score: NutriScore, percent: Int -> "${score.displayName} $percent%" }
        assertEquals(
            "A 40%, B 30%, C 20%, E 10%",
            nutriScoreSpoken(
                mapOf(
                    NutriScore.A to 4,
                    NutriScore.B to 3,
                    NutriScore.C to 2,
                    NutriScore.E to 1,
                ),
                say,
            ),
        )
        assertEquals("D 100%", nutriScoreSpoken(mapOf(NutriScore.D to 1), say))
        assertEquals("", nutriScoreSpoken(emptyMap(), say))
        assertEquals("A 50%", nutriScoreSpoken(mapOf(NutriScore.A to 1, NutriScore.UNKNOWN to 1), say))
    }
}

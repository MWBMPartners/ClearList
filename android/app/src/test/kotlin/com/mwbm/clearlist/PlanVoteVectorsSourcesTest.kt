package com.mwbm.clearlist

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The ideas-board vectors (holiday plan M9.4) can't drift between the platforms: iOS's ClearlistTests/IdeaOrderVectors.json is
 * the canonical file and `:core:features-logic`'s test resource of the same name must be byte-identical, for its PlanVotesTest.
 */
class PlanVoteVectorsSourcesTest {
    @Test
    fun `the Android idea order vectors are the iOS file, byte for byte`() {
        val ios = File(checkNotNull(System.getProperty("clearlist.iosSources")), "ClearlistTests/IdeaOrderVectors.json")
        val android =
            File(
                checkNotNull(System.getProperty("clearlist.androidRoot")),
                "core/features-logic/src/test/resources/IdeaOrderVectors.json",
            )
        assertTrue("iOS vectors exist", ios.isFile)
        assertTrue("Android copy exists", android.isFile)
        assertArrayEquals(ios.readBytes(), android.readBytes())
    }
}

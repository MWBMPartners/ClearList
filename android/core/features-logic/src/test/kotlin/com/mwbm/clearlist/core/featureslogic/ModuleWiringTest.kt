package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertTrue

/** Builds and runs without an Android SDK (PLAN.md §2.1). Replaced by real tests as the module fills in. */
class ModuleWiringTest {
    @Test
    fun `module builds and runs on the JVM`() {
        assertTrue(Runtime.version().feature() >= 17)
    }
}

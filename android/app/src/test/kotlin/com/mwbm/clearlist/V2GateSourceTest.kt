package com.mwbm.clearlist

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * A build that doesn't offer V2 (a public release) must ignore a stored V2 switch, which Android's backup can bring over
 * from a testing build. So only [com.mwbm.clearlist.core.data.V2Switch] may read it.
 */
class V2GateSourceTest {
    @Test
    fun `nothing reads the stored V2 switch round V2Switch`() {
        val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
        val direct = Regex("""settings\s*(\[|\.flow\()\s*AppSetting\.V2_SHELL""")
        val readers =
            root
                .walkTopDown()
                .onEnter { it.name != "build" && it.name != "test" }
                .filter { it.extension == "kt" && direct.containsMatchIn(it.readText()) }
                .map { it.name }
                .sorted()
                .toList()
        // SettingsViewModel only watches it to redraw its rows; what it shows comes from V2Switch.
        assertEquals(listOf("SettingsViewModel.kt", "V2Switch.kt"), readers)
    }
}

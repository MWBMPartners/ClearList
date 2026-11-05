package com.mwbm.clearlist

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every custom layout places its children by the layout direction (`placeRelative`), as Row and Box do: right to left
 * a sheet's Cancel goes to the right and its Done to the left, as UIKit's bar items do. Seven modules' sheet bars,
 * Share Out's segmented control and grid, a list's avatars and Settings' list type row placed theirs from the left
 * with `place`, which ar-XB on the emulator showed in Scan List and `RightToLeftScreensTest`'s Item Details and
 * Settings had recorded (iteration 115).
 */
class RightToLeftSourcesTest {
    private val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))

    @Test
    fun `no layout places a child from the left whatever the direction`() {
        val absolute = Regex("""\.place\(""")
        val problems =
            listOf("app", "widget", "wear", "core/designsystem")
                .plus(File(root, "feature").listFiles().orEmpty().map { "feature/${it.name}" })
                .map { File(root, "$it/src/main/kotlin") }
                .filter { it.isDirectory }
                .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }
                .flatMap { file ->
                    file.readLines().mapIndexedNotNull { index, line ->
                        if (absolute.containsMatchIn(line)) "${file.relativeTo(root).path}:${index + 1}: ${line.trim()}" else null
                    }
                }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }
}

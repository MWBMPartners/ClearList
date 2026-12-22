package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FileByHandDraft
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/** The "File by Hand" sheet's content in each style, light and dark (src/test/screenshots/inbox-by-hand). Made-up data. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h500dp-hdpi")
class FileByHandScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun sheet() {
        val list = ClearList(id = UUID(0, 1), name = "Groceries")
        val actions =
            object : FileByHandActions {
                override suspend fun draft(itemId: UUID) =
                    FileByHandDraft(itemId, "Village fête, Saturday 2 May", listOf(list), list.id, fileIsDropped = true)

                override suspend fun save(
                    itemId: UUID,
                    name: String,
                    listId: UUID?,
                ) = FileByHandOutcome.SAVED
            }
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    FileByHandContent(UUID(0, 2), actions) {}
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox-by-hand/sheet-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun parameters(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

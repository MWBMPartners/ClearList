package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every icon, in SF Symbol name order, so a changed or broken drawable shows up in review. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class IconSheetScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun icons() {
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                val colors = ClearlistTheme.colors
                Column(
                    Modifier.width(360.dp).background(colors.surface).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ClearlistIcons.symbols.sorted().chunked(12).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { SymbolIcon(it, it, colors.text, size = 24.dp) }
                        }
                    }
                }
            }
        }
        compose.captureRoot("src/test/screenshots/icons/all-symbols.png")
    }
}

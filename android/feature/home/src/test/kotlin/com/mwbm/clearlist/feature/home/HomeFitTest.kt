package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.leadsBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Archive sheet and Home's alert dialogs at font scale 2.0, Android's largest, and right to left (AND-T22): no text
 * cut off, split across lines or running into the next ([TextFit]); Done, the sheet's leading button, on the right and
 * a row's Restore pill on the left in right to left; a dialog's buttons gathered at the trailing edge, Cancel to the
 * right of Save. No images are recorded.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = HOME_QUALIFIERS, fontScale = 2.0f)
class HomeFitTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        direction: LayoutDirection,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                // The library's test application doesn't declare supportsRtl, so the direction is given as the screenshot tests do.
                CompositionLocalProvider(
                    LocalPromptWindow provides PromptWindow { _, body -> body() },
                    LocalSheetsInPlace provides SheetsInPlace(),
                    LocalLayoutDirection provides direction,
                ) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
    }

    private fun archive(direction: LayoutDirection) =
        show(direction) {
            ArchiveSheet(HomeSamples.state(seed = archived()), HomeActions(), onDismiss = {})
        }

    private fun archived() =
        HomeSamples.seed().let { seed ->
            val list = seed.lists.first { it.name == "Weekend away" }
            seed.copy(lists = seed.lists.map { if (it.id == list.id) it.copy(archiveReason = "Seasonal") else it })
        }

    private fun assertFits() = assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))

    /** The button sits on the trailing side: Done is a confirmation, on the right (left in right to left), as on iOS. */
    private fun trailingHalf(
        direction: LayoutDirection,
        text: String,
    ) {
        val bounds = compose.onNode(hasText(text, substring = true) and hasClickAction()).getBoundsInRoot()
        val centre = (bounds.left + bounds.right) / 2
        if (direction ==
            LayoutDirection.Rtl
        ) {
            assertTrue("$text at $centre", centre < 201.dp)
        } else {
            assertTrue("$text at $centre", centre > 201.dp)
        }
    }

    private fun assertButtonsMirror(direction: LayoutDirection) =
        assertTrue(
            leadsBefore(
                direction,
                compose.onNode(hasText("Cancel", substring = true) and hasClickAction()),
                compose.onNode(hasText("Save", substring = true) and hasClickAction()),
            ),
        )

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `the archive and Home's dialogs fit at the largest text and right to left`() {
        archive(LayoutDirection.Rtl)
        assertFits()
        trailingHalf(LayoutDirection.Rtl, "Done")
        assertTrue(compose.onNodeWithTag(archivedRestoreTag("Weekend away")).getBoundsInRoot().right < 201.dp)
    }

    @Test
    fun `the archive fits at the largest text, left to right`() {
        archive(LayoutDirection.Ltr)
        assertFits()
        trailingHalf(LayoutDirection.Ltr, "Done")
        assertTrue(compose.onNodeWithTag(archivedRestoreTag("Weekend away")).getBoundsInRoot().left > 201.dp)
    }

    @Test
    fun `the rename dialog fits at the largest text`() {
        show(LayoutDirection.Ltr) { RenameDialog("Weekend away", false, {}, {}) }
        assertFits()
        assertButtonsMirror(LayoutDirection.Ltr)
    }

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `the rename dialog fits at the largest text and right to left`() {
        show(LayoutDirection.Rtl) { RenameDialog("Weekend away", false, {}, {}) }
        assertFits()
        assertButtonsMirror(LayoutDirection.Rtl)
    }

    @Test
    fun `the archive reason dialog fits at the largest text`() {
        show(LayoutDirection.Ltr) { ArchiveReasonDialog("Things to do with the LOML", {}, {}) }
        assertFits()
    }

    @Test
    fun `the template and clear collected dialogs fit at the largest text`() {
        show(LayoutDirection.Ltr) { StartFromTemplateDialog("Weekend away", {}, {}) }
        assertFits()
    }

    @Test
    fun `clearing collected items fits at the largest text`() {
        show(LayoutDirection.Ltr) { ClearCollectedDialog("Groceries", 12, {}, {}) }
        assertFits()
    }

    @Test
    fun `a refused delete fits at the largest text`() {
        show(LayoutDirection.Ltr) { CouldntDeleteDialog("Only the owner can delete a shared list. Ask them, or leave it.", {}) }
        assertFits()
    }
}

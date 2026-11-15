package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.testing.screenshot.TextFit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Event sheet at font scale 2.0, Android's largest (AND-T26; it is not in the app's
 * `FontScaleScreensTest`): no text is cut off, split across lines or run into the next ([TextFit]). The sheet is
 * composed on its own, over the gallery's lists. No images are recorded.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
class EventSheetFitTest {
    @get:Rule
    val compose = createComposeRule()

    private fun fits(content: @Composable () -> Unit) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalNow provides { Gallery.NOW },
                    LocalZone provides { Gallery.ZONE },
                    LocalSheetWindow provides inPlaceSheetWindow(),
                ) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
    }

    private fun event(
        list: ClearList,
        members: List<ListMember> = emptyList(),
    ) {
        val content = checkNotNull(Gallery.state(list, Gallery.lomlItems, members = members).content)
        fits {
            EventSheet(
                list,
                content.people,
                Gallery.eventReplies,
                replyFailed = false,
                actions = ListDetailActions(),
                onDismiss = {},
                initialDetent = SheetDetent.Large,
            )
        }
    }

    @Test
    fun `event sheets fit at the largest text, an event with a place`() = event(Gallery.eventLoml)

    @Test
    fun `the event sheet fits at the largest text with no date`() = event(Gallery.loml)
}

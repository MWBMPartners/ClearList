package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.data.inbox.AiList
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ListLock
import com.mwbm.clearlist.core.featureslogic.ListLockReason
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Private Lists page (ClearList V2 A13), a lock of each kind, in each of the five styles, light and dark
 * (src/test/screenshots/private-lists/<style>-<mode>.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class PrivateListsStylesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val lists =
        listOf(
            AiList("a", "Narrowboat", ListLock(false, null)),
            AiList("b", "Flat share", ListLock(true, ListLockReason.SHARED), ListLockReason.SHARED),
            AiList("c", "Surgery", ListLock(true, ListLockReason.SENSITIVE), ListLockReason.SENSITIVE),
            AiList("d", "Shed", ListLock(true, ListLockReason.ONLY_HERE)),
            AiList("e", "Presents", ListLock(false, null, isUnsaved = true, isLeftOut = true)),
        )

    @Test
    fun privateLists() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { PrivateListsContent(lists, { _, _ -> }, {}) }
            }
        }
        compose.captureRoot("src/test/screenshots/private-lists/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun review() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    PrivateListsContent(lists, { _, _ -> }, {}, review = true)
                }
            }
        }
        compose.captureRoot("src/test/screenshots/private-lists-review/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

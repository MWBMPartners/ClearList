package com.mwbm.clearlist.feature.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Share List in each style, light and dark (src/test/screenshots/share/<state>-<style>-<mode>.png) beside the iOS
 * references docs/ios-reference/components/share-*-<style>-<mode>.png (the debug gallery patch's states, same names):
 * signed out (`share-signin`), not shared yet (`share-new`), shared as its owner at the medium and large detents
 * (`share-owner`, `share-owner-large`) and as a member (`share-member`). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShareListScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        state: ShareListState,
        detent: SheetDetent = SheetDetent.Medium,
    ) {
        compose.showForCapture(style, dark) { Sheet(state, detent) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/share/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun signIn() = capture("share-signin", ShareListSamples.signedOut())

    @Test
    fun notShared() = capture("share-new", ShareListSamples.notShared())

    @Test
    fun owner() = capture("share-owner", ShareListSamples.owner())

    @Test
    fun ownerLarge() = capture("share-owner-large", ShareListSamples.owner(), SheetDetent.Large)

    @Test
    fun member() = capture("share-member", ShareListSamples.member())

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/** The sheet in place over an iPhone-sized screen, at [detent], at the samples' time. */
@Composable
internal fun Sheet(
    state: ShareListState,
    detent: SheetDetent = SheetDetent.Medium,
    actions: ShareListActions = ShareListActions(),
) {
    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
        PhoneFrame {}
        ShareListSheet(
            state,
            actions,
            onDismiss = {},
            onLeave = {},
            now = ShareListSamples.now,
            zone = ShareListSamples.zone,
            initialDetent = detent,
        )
    }
}

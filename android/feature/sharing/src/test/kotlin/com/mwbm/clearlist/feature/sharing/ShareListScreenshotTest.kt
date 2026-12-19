package com.mwbm.clearlist.feature.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.testing.screenshot.captureRoot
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
        compose.captureRoot("src/test/screenshots/share/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun signIn() = capture("share-signin", ShareListSamples.signedOut())

    @Test
    fun notShared() = capture("share-new", ShareListSamples.notShared())

    @Test
    fun owner() = capture("share-owner", ShareListSamples.owner())

    @Test
    fun ownerLarge() = capture("share-owner-large", ShareListSamples.owner(), SheetDetent.Large)

    /** "Code for a Watch" beside the invite links, with both switches on (docs/widgets/DESIGN.md §8.6; OWNER REVIEW copy). */
    @Test
    fun ownerWatchCode() =
        capture("share-owner-watchcode", ShareListSamples.owner().copy(watchCode = WatchCodeUi(available = true)), SheetDetent.Large)

    @Test
    fun member() = capture("share-member", ShareListSamples.member())

    /** A shared group's own People sheet: its invite link and people (`docs/STYLE_COVERAGE.md` row 28 of the share family, GA-02). */
    @Test
    fun groupOwner() = capture("share-group-owner", ShareListSamples.groupOwner(), SheetDetent.Large)

    /** A list in a group: its own people, "Through Holiday", and the note to use the group (STYLE_COVERAGE row 29). */
    @Test
    fun inGroupOwner() = capture("share-in-group-owner", ShareListSamples.inGroupOwner(), SheetDetent.Large)

    /** The same list as a list-only member sees it: the group's people with no heading naming the group. */
    @Test
    fun inGroupListOnly() = capture("share-in-group-listonly", ShareListSamples.inGroupListOnly(), SheetDetent.Large)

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

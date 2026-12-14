package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID

// "I didn't have any" (M9.10, docs/plans/designs/M9d-grocery-splits-optout-price.md §2.5): the claim screen's rows with the None
// capsule, the caption and the warning "Nobody had this", and Split the Rest's message. New baselines only, under
// src/test/screenshots/bills/. iOS: ViewsComponentsBillLineRow.swift, ViewsBillClaimView.swift.

private const val NONE_QUALIFIERS = "en-rGB-w402dp-h874dp-hdpi"

private val noneMe = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
private val noneSam = UUID.fromString("00000000-0000-4000-8000-0000000000a2")
private val nonePasta = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
private val noneWine = UUID.fromString("00000000-0000-4000-8000-0000000000b2")
private val noneCake = UUID.fromString("00000000-0000-4000-8000-0000000000b3")
private val noneSoup = UUID.fromString("00000000-0000-4000-8000-0000000000b4")

/**
 * Pasta (unclaimed: None off), 2 × Wine (Sam has one, You said none: the caption, None on), Cake (You and Sam said none: "Nobody had
 * this", None on) and Soup (Sam's: no capsule); You and Sam (a guest) are on it, You manage it.
 */
private fun noneBill(): BillSnapshot =
    BillSnapshot(
        id = UUID.fromString("00000000-0000-4000-8000-0000000000c1"),
        merchant = "Dishoom",
        billDate = "2026-11-07",
        currency = "GBP",
        payerParticipantId = noneMe,
        createdAt = Instant.parse("2026-11-07T19:00:00Z"),
        participants =
            listOf(
                BillSnapshot.Participant(noneMe, BillSnapshot.Participant.Kind.Me, null, 0),
                BillSnapshot.Participant(noneSam, BillSnapshot.Participant.Kind.Guest, "Sam", 1),
            ),
        lines =
            listOf(
                BillSnapshot.Line(nonePasta, "Pasta", 1, null, 1200, 0),
                BillSnapshot.Line(noneWine, "Wine", 2, 1500, 3000, 1),
                BillSnapshot.Line(noneCake, "Cake", 1, null, 500, 2),
                BillSnapshot.Line(noneSoup, "Soup", 1, null, 600, 3),
            ),
        claims =
            listOf(
                BillMath.Claim(noneWine, noneSam, BillMath.PARTS_PER_UNIT),
                BillMath.Claim(noneSoup, noneSam, BillMath.PARTS_PER_UNIT),
            ),
        hadNone =
            setOf(
                BillMath.LinePerson(noneWine, noneMe),
                BillMath.LinePerson(noneCake, noneMe),
                BillMath.LinePerson(noneCake, noneSam),
            ),
    )

@Composable
private fun NoneFrame(
    dark: Boolean,
    rtl: Boolean,
    content: @Composable () -> Unit,
) {
    ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
        CompositionLocalProvider(
            LocalSheetWindow provides inPlaceSheetWindow(62.dp),
            LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) { Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() } }
    }
}

@Composable
private fun NoneClaim(alert: String? = null) {
    val bill = noneBill()
    val state = BillClaimState(loaded = true, bill = bill, manages = true, myParticipantId = noneMe, canMark = true)
    BillSheet(onDismiss = {}) { close ->
        BillClaimPage(
            state,
            BillClaimActions(),
            BillRef(bill.id, null, false),
            leading = {},
            leave = {},
            initialAlert = alert,
            done = { SheetButton("Done", barButtonText(), onClick = close) },
        )
    }
}

/** The claim screen with the None capsule, the caption and "Nobody had this", and Split the Rest's message: light, dark and right to left. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = NONE_QUALIFIERS)
class BillNoneScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
        alert: String? = null,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { NoneFrame(dark, rtl) { NoneClaim(alert) } }
        compose.mainClock.advanceTimeBy(2_000)
        // The alert is a dialog window of its own (the app's own, not the in-place one): the whole screen is captured with it over the claim screen.
        compose.captureScreen("src/test/screenshots/bills/$name.png")
    }

    @Test
    fun claimNone() = shoot("claim-none")

    @Test
    fun claimNoneDark() = shoot("claim-none-dark", dark = true)

    @Test
    fun claimNoneRightToLeft() = shoot("claim-none-rtl", rtl = true)

    @Test
    fun splitRestMessage() = shoot("claim-split-rest-message", alert = "SPLIT_REST")

    @Test
    fun splitRestMessageDark() = shoot("claim-split-rest-message-dark", dark = true, alert = "SPLIT_REST")

    @Test
    fun splitRestMessageRightToLeft() = shoot("claim-split-rest-message-rtl", rtl = true, alert = "SPLIT_REST")
}

/** The same at the largest font scale: the rows stack and the capsule goes under the total. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = NONE_QUALIFIERS, fontScale = 2.0f)
class BillNoneLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        alert: String? = null,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { NoneFrame(dark = false, rtl = false) { NoneClaim(alert) } }
        compose.mainClock.advanceTimeBy(2_000)
        // The alert is a dialog window of its own (the app's own, not the in-place one): the whole screen is captured with it over the claim screen.
        compose.captureScreen("src/test/screenshots/bills/$name.png")
    }

    @Test
    fun claimNoneAtFontScale2() = shoot("claim-none-font-2")

    @Test
    fun splitRestMessageAtFontScale2() = shoot("claim-split-rest-message-font-2", alert = "SPLIT_REST")
}

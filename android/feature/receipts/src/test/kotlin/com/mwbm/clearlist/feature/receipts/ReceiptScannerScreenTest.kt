package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The scanner's sheet and camera as TalkBack and a tap reach them (iOS `ReceiptScannerView`, `ImageSourcePicker`,
 * `ReceiptAIFallbackBanner`; UIKit's camera picker), drawn in place over an iPhone-sized screen.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ReceiptScannerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        ReceiptScannerActions(
            scanPaperReceipt = { calls += "camera" },
            uploadPhoto = { calls += "library" },
            importFiles = { calls += "files" },
            tryAnotherPhoto = { calls += "another" },
            enterManually = { calls += "manual" },
            enterBillManually = { calls += "bill-manual" },
        )

    private fun show(
        state: ReceiptScannerState,
        cameraAvailable: Boolean = true,
        review: ReceiptReview? = null,
        onDismiss: () -> Unit = { calls += "dismiss" },
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { ReceiptScannerSheet(state, actions, cameraAvailable, LIST, review, onDismiss) }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    /** Lets the sheet slide away. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun `the sources read as iOS's, each a button, and the allowance sits at the foot`() {
        show(ReceiptScannerState(allowance = ReceiptSamples.threeLeft))
        compose.onNodeWithText("Scan Receipt").assert(isHeading())
        compose.onNodeWithText("Add Receipt").assert(isHeading())
        compose.onNodeWithText("Photograph a paper receipt, upload a\nscreenshot, or import a digital receipt.").assertIsDisplayed()
        compose.onNodeWithTag("scan-allowance").assertIsDisplayed()
        compose.onNodeWithText("AI scans: 3 of 4 left this month").assertIsDisplayed()
        for (source in listOf("Scan Paper Receipt", "Upload Screenshot or Photo", "Import from Files")) {
            compose.onNodeWithText(source).assertHasClickAction()
        }
        compose.onNodeWithText("Scan Paper Receipt").performClick()
        compose.onNodeWithText("Upload Screenshot or Photo").performClick()
        compose.onNodeWithText("Import from Files").performClick()
        assertEquals(listOf("camera", "library", "files"), calls)
    }

    @Test
    fun `with no camera there's no Scan Paper Receipt, and with no allowance yet no line`() {
        show(ReceiptScannerState(), cameraAvailable = false)
        compose.onNodeWithText("Scan Paper Receipt").assertDoesNotExist()
        compose.onNodeWithText("Upload Screenshot or Photo").assertIsDisplayed()
        compose.onNodeWithTag("scan-allowance").assertDoesNotExist()
    }

    @Test
    fun `scans used up, the foot says when they come back`() {
        show(ReceiptScannerState(allowance = ReceiptSamples.noneLeft))
        compose.onNodeWithText("No AI scans left · Resets 1 Nov").assertIsDisplayed()
    }

    @Test
    fun `Cancel closes the scanner`() {
        show(ReceiptScannerState())
        compose.onNodeWithText("Cancel").assert(hasRole(Role.Button)).performClick()
        settle()
        assertEquals(listOf("dismiss"), calls)
    }

    @Test
    fun `reading with AI shows the sparkles, on the device the spinner and why the AI couldn't`() {
        var state by mutableStateOf(
            ReceiptScannerState(phase = ScanPhase.PROCESSING, photo = ReceiptSamples.receiptPhoto(), usingAi = true),
        )
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { ReceiptScannerSheet(state, actions, true, null, null) {} }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Analysing with AI…").assertIsDisplayed()
        compose.onNodeWithText("Reading your receipt…").assertIsDisplayed()
        compose.onNodeWithText("Reading receipt…").assertDoesNotExist()

        state = state.copy(usingAi = false, aiFallbackMessage = ReceiptSamples.LIMIT_MESSAGE)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Reading receipt…").assertIsDisplayed()
        compose.onNodeWithText("Extracting items, prices, and totals").assertIsDisplayed()
        // TalkBack reads the banner as one line.
        compose
            .onNodeWithContentDescription(
                "The AI didn't read this receipt, so your phone did. Check the items. ${ReceiptSamples.LIMIT_MESSAGE}",
            ).assertIsDisplayed()
        compose.onNodeWithText("Analysing with AI…").assertDoesNotExist()
    }

    @Test
    fun `nothing read offers another photo or the items by hand`() {
        show(ReceiptScannerState(phase = ScanPhase.NO_ITEMS, aiFallbackMessage = "Check your connection and try again."))
        compose.onNodeWithText("No Items Found").assert(isHeading())
        compose
            .onNodeWithText("We couldn't read any items on this receipt. Try a sharper, well-lit photo of the whole receipt.")
            .assertIsDisplayed()
        compose
            .onNodeWithContentDescription(
                "The AI didn't read this receipt, so your phone did. Check the items. Check your connection and try again.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Try Another Photo").performClick()
        compose.onNodeWithText("Enter Items Manually").performClick()
        assertEquals(listOf("another", "manual"), calls)
    }

    @Test
    fun `a read receipt goes to the review screen, with the list it was scanned for and the AI's reason`() {
        val parsed = ParsedReceipt(storeName = "Tesco")
        var reviewed: ScannedReceipt? = null
        val review =
            ReceiptReview { receipt, done ->
                reviewed = receipt
                ReviewStandIn(done)
            }
        show(ReceiptScannerState(phase = ScanPhase.REVIEW, parsed = parsed, aiFallbackMessage = "boom"), review = review)
        assertEquals(ScannedReceipt(parsed, LIST, "boom"), reviewed)
        // iOS hides the scanner's title and Cancel while reviewing: the review screen has its own.
        compose.onNodeWithText("Scan Receipt").assertDoesNotExist()
        compose.onNodeWithText("review").performClick()
        settle()
        assertEquals(listOf("dismiss"), calls)
    }

    @Test
    fun `with no review screen yet, a read receipt closes the scanner`() {
        show(ReceiptScannerState(phase = ScanPhase.REVIEW, parsed = ReceiptParser.parse(ReceiptSamples.tillLines)))
        settle()
        assertEquals(listOf("dismiss"), calls)
    }

    // The camera

    private fun camera(
        access: CameraAccess,
        session: CameraSession = FakeCamera(ReceiptSamples.receiptPhoto()),
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone {
                    ReceiptCameraScreen(
                        access = access,
                        session = session,
                        onPhoto = { calls += "photo ${it.width}x${it.height}" },
                        onCancel = { calls += "cancel" },
                        onOpenSettings = { calls += "settings" },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    @Test
    fun `the shutter takes a photo, Retake goes back to the camera, and Use Photo hands it over`() {
        val session = FakeCamera(ReceiptSamples.receiptPhoto())
        camera(CameraAccess.GRANTED, session)
        compose.onNodeWithContentDescription("Take Picture").assert(hasRole(Role.Button)).performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, session.captures)
        compose.onNodeWithText("Retake").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Take Picture").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Use Photo").performClick()
        assertEquals(listOf("photo 600x900"), calls)
    }

    @Test
    fun `Cancel leaves the camera`() {
        camera(CameraAccess.GRANTED)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun `a refused camera says why in iOS's words and opens the settings`() {
        camera(CameraAccess.DENIED)
        compose.onNodeWithText("Camera Access Needed").assert(isHeading())
        compose.onNodeWithText("ClearList uses the camera to scan barcodes, receipts, handwritten lists and recipes.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Take Picture").assert(
            SemanticsMatcher("disabled") {
                it.config.getOrNull(SemanticsProperties.Disabled) !=
                    null
            },
        )
        compose.onNodeWithText("Open Settings").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("settings", "cancel"), calls)
        assertTrue(calls.none { it.startsWith("photo") })
    }

    // Scan Bill (holiday plan M7)

    private fun showBill(
        state: ReceiptScannerState,
        billReview: BillReview? = null,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { ReceiptScannerFrame(state, actions, true, LIST, null, ScanPurpose.BILL, billReview) { calls += "dismiss" } }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun `the bill scanner says what it reads and offers to enter a bill by hand`() {
        showBill(ReceiptScannerState())
        compose.onNodeWithText("Scan Bill").assertIsDisplayed()
        compose.onNodeWithText("Add Bill").assertIsDisplayed()
        compose.onNodeWithText("Photograph the bill, or upload a photo or screenshot of it.").assertIsDisplayed()
        // The camera's button names the bill too (TC11).
        compose.onNodeWithText("Scan Paper Bill").assertHasClickAction()
        compose.onNodeWithText("Scan Paper Receipt").assertDoesNotExist()
        compose.onNodeWithTag("scanner-bill-manual").assertIsDisplayed()
        compose.onNodeWithText("Enter Bill Manually").performClick()
        assertEquals(listOf("bill-manual"), calls)
    }

    @Test
    fun `reading a bill and finding no lines use the bill's words`() {
        showBill(ReceiptScannerState(phase = ScanPhase.PROCESSING, usingAi = true))
        compose.onNodeWithText("Reading your bill…").assertIsDisplayed()
        compose.onNodeWithText("Finding lines, service and tip").assertIsDisplayed()
    }

    @Test
    fun `no lines found offers another photo or a bill by hand`() {
        showBill(ReceiptScannerState(phase = ScanPhase.NO_ITEMS, aiFallbackMessage = "Check your connection and try again."))
        compose.onNodeWithText("No Lines Found").assertIsDisplayed()
        compose.onNodeWithText("We couldn't read any lines on this bill. Try a sharper photo, or enter it by hand.").assertIsDisplayed()
        // The fallback banner names the bill and its lines (audit M11).
        compose
            .onNodeWithContentDescription(
                "The AI didn't read this bill, so your phone did. Check the lines. Check your connection and try again.",
            ).assertIsDisplayed()
        compose.onNodeWithTag("scanner-bill-manual").assertIsDisplayed()
    }

    @Test
    fun `a read bill goes to the bill review`() {
        showBill(
            ReceiptScannerState(
                phase = ScanPhase.REVIEW,
                billDraft =
                    com.mwbm.clearlist.core.featureslogic
                        .BillDraft(),
            ),
            BillReview { _, _, _ ->
                calls +=
                    "editor"
            },
        )
        assertTrue("editor" in calls)
    }

    private companion object {
        val LIST: UUID = UUID.fromString("00000000-0000-4000-8000-000000000001")
    }
}

@Composable
private fun ReviewStandIn(done: () -> Unit) {
    // The whole review's space: a short word at the sheet's top-left corner lies outside its rounded clip, where a
    // tap reaches the dim behind (which dismissed the sheet before the review made it undismissible).
    BasicText("review", Modifier.fillMaxSize().clickable(onClick = done))
}

package com.mwbm.clearlist.feature.receipts

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ScannedListItems
import com.mwbm.clearlist.core.featureslogic.ScannedListLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Scan List as TalkBack and a tap reach it (iOS `OCRScanSheet`, `ImageSourcePicker`; UIKit's camera picker), drawn in
 * place over an iPhone-sized screen: first on a given state, then on its view model with a fake camera, recogniser and
 * photo picker.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class OcrScanSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        OcrScanActions(
            takePhoto = { calls += "camera" },
            chooseFromLibrary = { calls += "library" },
            toggle = { calls += "toggle $it" },
            toggleAll = { calls += "all" },
            add = { calls += "add ${it.joinToString()}" },
            pickAgain = { calls += "again" },
        )

    private val read = ScannedListItems.of(ScannedListLines.parse(ReceiptSamples.listLines, mapOf("milk" to "🥛")))

    private fun show(
        state: OcrScanState,
        cameraAvailable: Boolean = true,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Phone { OcrScanSheet(state, actions, cameraAvailable, GREEN) { calls += "dismiss" } }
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

    private val disabled = SemanticsMatcher("disabled") { it.config.getOrNull(SemanticsProperties.Disabled) != null }

    @Test
    fun `the sources read as iOS's, each a button, under Scan List with Cancel`() {
        show(OcrScanState())
        compose.onNodeWithText("Scan List").assert(isHeading())
        compose.onNodeWithText("Scan a List").assert(isHeading())
        compose.onNodeWithText("Take a photo or choose a screenshot\nto import items automatically.").assertIsDisplayed()
        compose.onNode(hasText("Take a Photo") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        compose.onNode(hasText("Choose from Library") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        // Only the preview has Rescan; Scan List has no Files.
        compose.onNodeWithText("Rescan").assertDoesNotExist()
        compose.onNodeWithText("Import from Files").assertDoesNotExist()
        assertEquals(listOf("camera", "library"), calls)
    }

    @Test
    fun `with no camera there's no Take a Photo`() {
        show(OcrScanState(), cameraAvailable = false)
        compose.onNodeWithText("Take a Photo").assertDoesNotExist()
        compose.onNodeWithText("Choose from Library").assertHasClickAction()
    }

    @Test
    fun `Cancel closes the sheet`() {
        show(OcrScanState())
        compose.onNodeWithText("Cancel").assert(hasRole(Role.Button)).performClick()
        settle()
        assertEquals(listOf("dismiss"), calls)
    }

    @Test
    fun `reading says so`() {
        show(OcrScanState(phase = OcrScanPhase.PROCESSING))
        compose.onNodeWithText("Reading text…").assertIsDisplayed()
        compose.onNodeWithText("Scan a List").assertDoesNotExist()
    }

    @Test
    fun `the lines read are each a button reading its name and whether it's chosen`() {
        show(OcrScanState(OcrScanPhase.PREVIEW, read.toggled(1)))
        compose.onNodeWithText("6 items found").assert(isHeading())
        val milk = compose.onNodeWithTag(ocrLineTag(0))
        milk.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Milk")))
        milk.assert(hasRole(Role.Button)).assertIsSelected()
        // The emoji and the name aren't read again: the row's label is the name, as iOS's `accessibilityLabel`.
        compose.onNodeWithText("🥛").assertDoesNotExist()
        compose.onNodeWithText("Milk").assertDoesNotExist()
        compose.onNodeWithContentDescription("Bread").assertIsNotSelected()
        compose.onNodeWithContentDescription("Bread").performClick()
        compose.onNodeWithContentDescription("Olive oil").assertIsSelected()
        // Not all chosen: Select All.
        compose.onNode(hasText("Select All") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        compose.onNode(hasText("Add 5 Items") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        settle()
        assertEquals(
            listOf("toggle 1", "all", "add Milk, Free range eggs, Bananas, Greek yoghurt, Olive oil", "dismiss"),
            calls,
        )
    }

    @Test
    fun `every line chosen offers Deselect All, and Rescan goes back to the sources`() {
        show(OcrScanState(OcrScanPhase.PREVIEW, read))
        compose.onNodeWithText("Deselect All").performClick()
        compose.onNode(hasText("Rescan") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        compose.onNodeWithText("Add 6 Items").assertIsDisplayed()
        assertEquals(listOf("all", "again"), calls)
    }

    @Test
    fun `none chosen, Add says to choose some and does nothing`() {
        show(OcrScanState(OcrScanPhase.PREVIEW, read.allToggled()))
        compose.onNodeWithText("Select All").assertIsDisplayed()
        compose
            .onNode(hasText("Select Items to Add") and hasClickAction())
            .assert(disabled)
            .assertIsNotEnabled()
            .performClick()
        settle()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `one line reads in the singular`() {
        show(OcrScanState(OcrScanPhase.PREVIEW, ScannedListItems.of(ScannedListLines.parse(listOf("Milk"), emptyMap()))))
        compose.onNodeWithText("1 item found").assertIsDisplayed()
        compose.onNodeWithText("Add 1 Item").performClick()
        settle()
        assertEquals(listOf("add Milk", "dismiss"), calls)
    }

    @Test
    fun `no text found says why and offers Try Again`() {
        show(OcrScanState(phase = OcrScanPhase.NO_TEXT))
        compose.onNodeWithText("No Text Found").assert(isHeading())
        compose.onNodeWithText("Couldn't find any text in that photo.\nTry a clearer image with better lighting.").assertIsDisplayed()
        compose.onNode(hasText("Try Again") and hasClickAction()).assert(hasRole(Role.Button)).performClick()
        compose.onNodeWithText("Rescan").assertDoesNotExist()
        assertEquals(listOf("again"), calls)
    }
}

/**
 * Scan List on its view model, as the list opens it: the camera (allowed, or refused with iOS's words) and the photo
 * library through a scripted activity-result registry, a fake camera and recogniser; Add hands the chosen names over.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class OcrScanFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val images = FakeImages()
    private val recognizer = FakeRecognizer(ReceiptSamples.listLines)
    private val camera = FakeCamera(createBitmap(30, 40))
    private val added = mutableListOf<List<String>>()
    private var dismissed = 0
    private val picked = Uri.parse("content://media/picker/0/list.jpg")

    /** The permission prompt's answer, and what each launch asked for. */
    private var allows = true
    private val launched = mutableListOf<String>()

    private val registry =
        object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                when (contract) {
                    is ActivityResultContracts.RequestPermission -> {
                        launched += "permission $input"
                        if (allows) {
                            shadowOf(
                                ApplicationProvider.getApplicationContext<Application>(),
                            ).grantPermissions(Manifest.permission.CAMERA)
                        }
                        dispatchResult(requestCode, allows)
                    }
                    is ActivityResultContracts.PickVisualMedia -> {
                        launched += "library"
                        dispatchResult(requestCode, picked)
                    }
                    else -> error("unexpected $contract")
                }
            }
        }

    private fun open() {
        // Robolectric's device has no camera unless it's given one.
        shadowOf(ApplicationProvider.getApplicationContext<Application>().packageManager)
            .setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        images.picked[picked] = createBitmap(8, 8)
        val viewModel = OcrScanViewModel(images, recognizer, RememberedEmoji { mapOf("milk" to "🥛") })
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Registry {
                    Phone {
                        OcrScanSheet(viewModel, GREEN, { added += it }, { dismissed++ }) { camera }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Composable
    private fun Registry(content: @Composable () -> Unit) {
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, content = content)
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `a photo from the library is read, two lines left out, and the rest added as the sheet closes`() {
        open()
        compose.onNodeWithText("Choose from Library").performClick()
        waitFor("6 items found")
        compose.onNodeWithContentDescription("Bread").performClick()
        compose.onNodeWithContentDescription("Bananas").performClick()
        compose.onNodeWithText("Add 4 Items").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(listOf(listOf("Milk", "Free range eggs", "Greek yoghurt", "Olive oil")), added)
        assertEquals(1, dismissed)
        assertEquals(listOf("library"), launched)
    }

    @Test
    fun `allowed, Take a Photo opens the camera, and the photo taken is read`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).denyPermissions(Manifest.permission.CAMERA)
        open()
        compose.onNodeWithText("Take a Photo").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Take Picture").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Use Photo").performClick()
        waitFor("6 items found")
        assertEquals(1, camera.captures)
        assertEquals(listOf("permission ${Manifest.permission.CAMERA}"), launched)
        assertEquals(30, recognizer.read.single().width)
    }

    @Test
    fun `refused, the camera says why in iOS's words, and Cancel goes back to the sources`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).denyPermissions(Manifest.permission.CAMERA)
        allows = false
        open()
        compose.onNodeWithText("Take a Photo").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Camera Access Needed").assert(isHeading())
        compose.onNodeWithText("Clearlist uses the camera to scan barcodes, receipts, handwritten lists and recipes.").assertIsDisplayed()
        compose.onNodeWithText("Open Settings").assertHasClickAction()
        // The camera's Cancel, over the sheet's own.
        compose.onAllNodes(hasText("Cancel") and hasClickAction()).fetchSemanticsNodes().let { assertEquals(2, it.size) }
        compose.onAllNodes(hasText("Cancel") and hasClickAction())[1].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Camera Access Needed").assertDoesNotExist()
        compose.onNodeWithText("Scan a List").assertIsDisplayed()
        assertEquals(0, camera.captures)
        assertTrue(recognizer.read.isEmpty())
    }

    @Test
    fun `allowed already, the camera opens without asking`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.CAMERA)
        open()
        compose.onNodeWithText("Take a Photo").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Take Picture").assertHasClickAction()
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `a photo with nothing to add is No Text Found, and Try Again goes back to the sources`() {
        recognizer.lines = listOf("PRODUCE")
        open()
        compose.onNodeWithText("Choose from Library").performClick()
        waitFor("No Text Found")
        compose.onNodeWithText("Try Again").performClick()
        compose.onNodeWithText("Scan a List").assertIsDisplayed()
        assertTrue(added.isEmpty())
    }
}

/** Groceries' green in Native, as the list hands it over. */
private val GREEN = Color(0xFF34C759)

package com.mwbm.clearlist.feature.barcode

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BarcodeScanSession
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration

/**
 * The barcode scanner (iOS `BarcodeScannerSheet`) on its view model, with a camera that stands in for the real one and
 * Open Food Facts scripted: it asks for the camera the first time; a code read is looked up and its product closes the
 * scanner and goes to the list, Cancel adds nothing even mid-lookup, a miss shows why and then clears, and without the
 * camera it says what's wrong (Open Settings when it was refused).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class BarcodeScannerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeOpenFoodFacts()
    private val events = mutableListOf<String>()

    private fun show(camera: FakeCamera): BarcodeScannerViewModel {
        val viewModel = BarcodeScannerViewModel(server.lookup, camera)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                BarcodeScanner(
                    onScanned = { events += "scanned ${it.name} ${it.category.raw}" },
                    onDismiss = { events += "dismissed" },
                    viewModel = viewModel,
                )
            }
        }
        compose.waitForIdle()
        return viewModel
    }

    @Test
    fun `with the camera allowed it shows the live view and the hint, and a product read closes it and goes to the list`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val camera = FakeCamera()
        show(camera)
        compose.onNodeWithTag("camera").assertExists()
        compose.onNodeWithText("Point at a product barcode").assertIsDisplayed()
        compose.runOnIdle { camera.read("5000112548167") }
        compose.waitForIdle()
        // iOS `dismiss()`, then `onScanned` with the product's name and Open Food Facts' aisle.
        assertEquals(listOf("dismissed", "scanned Lurpak Slightly Salted Butter dairy"), events)
        assertEquals(listOf("/api/v2/product/5000112548167.json"), server.paths)
    }

    @Test
    fun `while a code is looked up it says so, and a miss says why until the same code can be tried again`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val held = CompletableDeferred<Unit>()
        server.answer = {
            held.await()
            HttpResponse(404, "{}")
        }
        val camera = FakeCamera()
        show(camera)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { camera.read("123") }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Looking up product…").assertIsDisplayed()
        // FL2-S4: the pill is a live region, so TalkBack says a code was read, and then what came of it.
        compose
            .onNode(hasText("Looking up product…"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        held.complete(Unit)
        compose.mainClock.advanceTimeByFrame()
        compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Product not found. Try adding it by name instead.") == 1 }
        // The view model's 2.5 s runs on the main looper's clock.
        MainLooper.idleFor(Duration.ofMillis(BarcodeScanSession.ERROR_SHOWN_MILLIS - 100))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Product not found. Try adding it by name instead.").assertIsDisplayed()
        MainLooper.idleFor(Duration.ofMillis(200))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Point at a product barcode").assertIsDisplayed()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `Cancel closes it, and a product found after adds nothing`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val held = CompletableDeferred<Unit>()
        server.answer = {
            held.await()
            HttpResponse(200, FakeOpenFoodFacts.PRODUCT)
        }
        val camera = FakeCamera()
        show(camera)
        compose.runOnIdle { camera.read("5000112548167") }
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        held.complete(Unit)
        compose.waitForIdle()
        assertEquals(listOf("dismissed"), events)
    }

    @Test
    fun `the first time it asks for the camera, as iOS does`() {
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        show(FakeCamera())
        assertEquals(
            listOf(Manifest.permission.CAMERA),
            shadowOf(compose.activity).lastRequestedPermission.requestedPermissions.toList(),
        )
        // Robolectric answers the prompt yes: the live view shows.
        compose.onNodeWithTag("camera").assertExists()
        compose.onNodeWithText("Point at a product barcode").assertIsDisplayed()
    }

    @Test
    fun `without a camera, or with it turned off, it says so`() {
        show(FakeCamera(CameraAccess.UNAVAILABLE))
        compose.onNodeWithText("No Camera Available").assertIsDisplayed()
        compose.onNodeWithText("This device has no camera to scan product barcodes.").assertIsDisplayed()
        assertFalse(compose.onAllNodesWithTextCount("Open Settings") > 0)
    }

    @Test
    fun `refused, it explains and opens the app's settings`() {
        var opened = 0
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                BarcodeScannerScreen(CameraAccess.DENIED, BarcodeScanSession.Status(), {}, {}, { opened++ })
            }
        }
        compose.onNodeWithText("Camera Access Needed").assertIsDisplayed()
        compose.onNodeWithText("Allow camera access in Settings to scan product barcodes.").assertIsDisplayed()
        compose.onNode(hasText("Open Settings") and hasClickAction()).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `restricted, it says the camera can't be used`() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                BarcodeScannerScreen(CameraAccess.RESTRICTED, BarcodeScanSession.Status(), {}, {}, {})
            }
        }
        compose.onNodeWithText("Camera Restricted").assertIsDisplayed()
        compose.onNodeWithText("Camera access is restricted on this device, so you can't scan product barcodes here.").assertIsDisplayed()
    }

    @Test
    fun `no connection says so`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        server.answer = { throw IOException("offline") }
        val camera = FakeCamera()
        show(camera)
        compose.runOnIdle { camera.read("123") }
        compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Network error. Check your connection and try again.") == 1 }
        assertTrue(events.isEmpty())
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(hasText(text)).fetchSemanticsNodes().size
}

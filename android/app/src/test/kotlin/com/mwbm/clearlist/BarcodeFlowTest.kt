package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.di.TestBarcodeCamera
import com.mwbm.clearlist.di.TestServer
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/**
 * The add bar's barcode scanner on the app's Hilt graph (M11e): "Scan a barcode" opens it over the list, a code the
 * camera reads is looked up on Open Food Facts (scripted), and the product is added to the list in its aisle as the
 * scanner closes (iOS ListDetailView's `BarcodeScannerSheet { addItem(name:category:) }`); Cancel adds nothing.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class BarcodeFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var camera: TestBarcodeCamera

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Every Open Food Facts product asked for. */
    private val lookups = CopyOnWriteArrayList<String>()

    private val openFoodFacts =
        HttpTransport { request, _ ->
            val path = request.url.encodedPath
            if (request.url.host == "world.openfoodfacts.org" && path.startsWith("/api/v2/product/")) {
                lookups += path
                HttpResponse(
                    200,
                    """{"status":1,"product":{"product_name":"Lurpak Slightly Salted Butter","categories_tags":["en:dairies","en:butters"]}}""",
                )
            } else {
                HttpResponse(404, "")
            }
        }

    @Before
    fun start() {
        hilt.inject()
        testServer.script(openFoodFacts)
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun groceries() =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .single()

    private fun stored() = runBlocking { items.items("", groceries().id) }.map { it.toDomain() }

    private fun openGroceries() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries().id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a scanned product is added to the list in its aisle as the scanner closes`() {
        openGroceries()
        compose.onNodeWithContentDescription("Scan a barcode").performClick()
        waitFor { camera.isShowing }
        compose.onNodeWithText("Point at a product barcode").assertExists()

        compose.runOnIdle { camera.read("5000112548167") }
        waitFor { stored().any { it.name == "Lurpak Slightly Salted Butter" } }
        val butter = stored().single { it.name == "Lurpak Slightly Salted Butter" }
        assertEquals(AisleCategory.DAIRY, butter.category)
        assertEquals(listOf("/api/v2/product/5000112548167.json"), lookups)
        waitFor { compose.onAllNodesWithText("Point at a product barcode").fetchSemanticsNodes().isEmpty() }
        waitFor { compose.onAllNodesWithText("Lurpak Slightly Salted Butter").fetchSemanticsNodes().isNotEmpty() }
        // Added as a typed item is, with the success haptic (iOS `addItem`, ViewsListDetailView.swift:1343-1346).
        waitFor { lastHaptic() == HapticFeedbackConstants.CONFIRM }
    }

    /** The haptic the list screen's Compose view last played (Robolectric records it). */
    private fun lastHaptic(): Int {
        fun composeView(view: View): View? {
            if (view.javaClass.simpleName == "AndroidComposeView") return view
            val group = view as? ViewGroup ?: return null
            return (0 until group.childCount).firstNotNullOfOrNull { composeView(group.getChildAt(it)) }
        }
        var played = -1
        scenario!!.onActivity { activity ->
            played = shadowOf(checkNotNull(composeView(activity.window.decorView))).lastHapticFeedbackPerformed()
        }
        return played
    }

    @Test
    fun `Cancel closes the scanner and adds nothing`() {
        openGroceries()
        val before = stored()
        compose.onNodeWithContentDescription("Scan a barcode").performClick()
        waitFor { camera.isShowing }
        compose.onNodeWithText("Cancel").performClick()
        waitFor { compose.onAllNodesWithText("Point at a product barcode").fetchSemanticsNodes().isEmpty() }
        assertEquals(before, stored())
        assertTrue(lookups.isEmpty())
    }
}

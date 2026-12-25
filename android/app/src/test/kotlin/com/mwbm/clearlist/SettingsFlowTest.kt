package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.inject.Inject

/**
 * Settings on the app's Hilt graph (M12a): Home's toolbar button opens it as a sheet over the Lists tab, a style
 * chosen there restyles the whole app while Settings is still open (the shell's theme reads the same setting), Done
 * closes it, and signed out its Sign In opens the sign-in sheet over it. (Signed in, Settings holds the display-name
 * field, and Robolectric never settles a text field in a dialog window: its account rows are tested in place.)
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class SettingsFlowTest {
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

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(
        text: String,
        substring: Boolean = false,
    ) = compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun settingsShown() = compose.onAllNodes(hasText("Settings") and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun canvas(style: ClearlistStyle): Int =
        ClearlistTokens
            .of(style, darkMode = false)
            .colors.canvas
            .toArgb()

    /** A pixel of [root] (the Activity's, or the sheet's dialog window) at a point given in dp. */
    private fun pixel(
        root: androidx.compose.ui.test.SemanticsNodeInteraction,
        xDp: Int,
        yDp: Int,
    ): Int {
        val image = root.captureToImage()
        val density = context.resources.displayMetrics.density
        val pixels = IntArray(1)
        image.readPixels(pixels, startX = (xDp * density).toInt(), startY = (yDp * density).toInt(), width = 1, height = 1)
        return pixels.single()
    }

    @Test
    fun `Home's Settings button opens Settings, a style chosen there restyles the app at once, and Done closes it`() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { settingsShown() }
        compose.onNodeWithText("Account").assertExists()
        compose.onNodeWithTag("style-native").assertExists()

        // The Features rows are above the style picker, which starts below the fold.
        compose.onNodeWithContentDescription("Light & Dark").performScrollTo()
        compose.onNodeWithTag("style-tint").performClick()
        waitFor { settings[AppSetting.APP_STYLE] == AppStyle.TINT }
        // The sheet restyles while it shows: Tint's canvas left of the form's headers (the sheet's own window).
        val sheet = compose.onAllNodes(isRoot())[1]
        waitFor { pixel(sheet, xDp = 8, yDp = 200) == canvas(ClearlistStyle.TINT) }
        compose.onNodeWithText("Every list in its own colour").assertExists()

        compose.onNodeWithText("Done").performClick()
        waitFor { !settingsShown() }
        // And so has everything under it.
        assertEquals(canvas(ClearlistStyle.TINT), pixel(compose.onRoot(), xDp = 2, yDp = 2))
    }

    @Test
    fun `signed out, Settings' Sign In opens the sign-in sheet over it, and Cancel comes back`() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { settingsShown() }
        compose.onNodeWithText("Sign in to use AI receipt scanning, cloud backup, and shared lists.").assertExists()
        compose.onNodeWithText("Sign In…").performClick()
        waitFor { shows("Sign in with Google") }
        compose.onNodeWithText("Sign in with Apple").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        waitFor { !shows("Sign in with Google") }
        compose.onNodeWithText("Sign In…").performScrollTo()
    }

    /** M12b: Data counts the lists this account sees, and Export Spending… opens M11g's Export Spending sheet over Settings. */
    @Test
    fun `Settings' Data counts the lists, and Export Spending opens its sheet over Settings`() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { settingsShown() }
        // The starter Groceries.
        compose.onNodeWithText("Export All Lists (Text)").performScrollTo()
        waitFor { shows("1 list") }
        compose.onNodeWithText("Clear Purchase History").performScrollTo()
        compose.onNodeWithText("Empty").assertExists()
        compose.onNodeWithText("Export Spending…").performScrollTo().performClick()
        waitFor { shows("Export Spending") }
        compose.onNodeWithText("All Receipts").assertExists()
        // Settings' Done is under it: the sheet's own, the last one drawn.
        compose.onAllNodesWithText("Done").onLast().performClick()
        waitFor { !shows("Export Spending") }
        assertTrue(settingsShown())
    }

    /**
     * M12d: About ▸ Credits ▸ Open-Source Libraries lists the libraries from the report the build bundled, and a
     * library's page shows its coordinates, its licence and the bundled text.
     */
    @Test
    fun `Credits lists the app's own libraries from the bundled report, each with its licence`() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { settingsShown() }
        compose.onNodeWithText("Credits").performScrollTo().performClick()
        waitFor { shows("ClearList is built with Jetpack Compose and Room.") }
        compose.onNodeWithText("Open-Source Libraries").performScrollTo().performClick()
        waitFor { shows("Activity") }
        compose.onNodeWithText("Activity").performClick()
        // The page reads the report again as it opens, titled by the coordinates until then: its licence shows once
        // that read is done (under a loaded `check`, after the title).
        waitFor { shows("androidx.activity:activity") && shows("Apache License 2.0") }
        compose.onNodeWithText("Apache License 2.0").assertExists()
        waitFor { shows("TERMS AND CONDITIONS FOR USE", substring = true) }
    }
}

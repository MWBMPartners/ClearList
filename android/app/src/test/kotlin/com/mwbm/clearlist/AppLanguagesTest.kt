package com.mwbm.clearlist

import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.AppLocale
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * The languages the app ships (M14b): English only, as iOS (Clearlist.xcodeproj's knownRegions), with no per-app
 * language choice, and the app run in English with the person's region on a phone set to another language.
 */
@RunWith(AndroidJUnit4::class)
class AppLanguagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** iOS's languages: the project's knownRegions less Base. A language added there fails here until Android has it. */
    @Test
    fun `the app is written in the languages iOS is`() {
        val project = File(checkNotNull(System.getProperty("clearlist.iosProject")), "project.pbxproj").readText()
        val regions =
            project
                .substringAfter("knownRegions = (")
                .substringBefore(");")
                .split(',')
                .map { it.trim().trim('"') }
                .filter { it.isNotEmpty() && it != "Base" }
        assertEquals(listOf("en"), regions)
        assertEquals(regions, AppLocale.LANGUAGES)
        // iOS has no string catalog or .lproj folder for another language either.
        val ios = IosSources.inputDir()
        val localised =
            ios
                .walkTopDown()
                .filter { it.name.endsWith(".xcstrings") || it.name.endsWith(".lproj") || it.name.endsWith(".strings") }
                .toList()
        assertEquals(emptyList<File>(), localised)
    }

    /**
     * With one language iOS offers no language choice (an app's Language row appears with a second), so Android
     * declares no `localeConfig` for Android 13's per-app languages, which would list English alone.
     */
    @Test
    fun `there is no per-app language choice`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("localeConfig"))
        assertFalse(File("src/main/res/xml/locales_config.xml").exists())
        assertFalse(File("src/main/res").listFiles().orEmpty().any { it.name.startsWith("values-") && it.name.length in 9..13 })
    }

    /** The libraries' translations are left out (`localeFilters`): Compose's own words stay English on a German phone. */
    @Test
    fun `the libraries' words stay English on a phone in another language`() {
        val german = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.GERMANY) })
        assertEquals("Selected", german.getString(androidx.compose.ui.R.string.selected))
        assertEquals("Close sheet", german.getString(androidx.compose.ui.R.string.close_sheet))
        val pseudo =
            context.createConfigurationContext(
                Configuration(context.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag("en-XA"))
                },
            )
        // A debug build's pseudo-locale is kept: the words are accented and longer.
        assertTrue(pseudo.getString(R.string.tab_lists), pseudo.getString(R.string.tab_lists) != "Lists")
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun `a German phone runs the app in English with Germany's formats, as iOS does`() {
        val configuration = compose.activity.resources.configuration
        assertEquals(Locale.forLanguageTag("en-DE"), configuration.locales[0])
        assertEquals(Locale.forLanguageTag("en-DE"), Locale.getDefault())
        compose.onNodeWithText("ClearList").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "ar-rEG")
    fun `an Arabic phone runs the app in English, left to right, as iOS does`() {
        assertEquals(Locale.forLanguageTag("en-EG"), compose.activity.resources.configuration.locales[0])
        assertEquals(View.LAYOUT_DIRECTION_LTR, compose.activity.resources.configuration.layoutDirection)
        assertEquals(View.LAYOUT_DIRECTION_LTR, compose.activity.window.decorView.layoutDirection)
    }

    @Test
    @Config(qualifiers = "ar-rXB")
    fun `the right-to-left pseudo-locale is kept, right to left`() {
        assertEquals(Locale.forLanguageTag("ar-XB"), compose.activity.resources.configuration.locales[0])
        assertEquals(View.LAYOUT_DIRECTION_RTL, compose.activity.window.decorView.layoutDirection)
    }

    @Test
    @Config(qualifiers = "en-rGB")
    fun `an English phone keeps its own locale`() {
        assertEquals(Locale.UK, compose.activity.resources.configuration.locales[0])
        assertEquals(Locale.UK, Locale.getDefault())
    }
}

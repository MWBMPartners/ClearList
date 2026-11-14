package com.mwbm.clearlist

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.OpenSourceNotices
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

/**
 * Settings ▸ Credits' licences as the app bundles them (M12d), read from its merged assets as the app reads them: the
 * report Licensee writes from the dependency graph at every build (so a new library lists itself, and `check` fails
 * while its licence isn't allowed in app/build.gradle.kts) has a text or a link for every library, an MIT or BSD
 * library its own notice, and the typefaces' licences are the files iOS ships.
 */
@Config(application = android.app.Application::class)
@RunWith(AndroidJUnit4::class)
class OpenSourceNoticesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun asset(path: String): String? =
        try {
            context.assets.open(path).use { it.readBytes().decodeToString() }
        } catch (_: FileNotFoundException) {
            null
        }

    private val libraries by lazy {
        OpenSourceNotices.parse(
            asset(OpenSourceNotices.LIBRARIES_PATH) ?: throw AssertionError("no ${OpenSourceNotices.LIBRARIES_PATH} in the app's assets"),
        )
    }

    @Test
    fun `the bundled report lists the app's libraries, its own modules' dependencies included`() {
        val coordinates = libraries.map { it.coordinates }.toSet()
        assertTrue("${libraries.size} libraries", libraries.size > 200)
        for (expected in listOf(
            // Compose and Room (the Credits' first line), Material's components.
            "androidx.compose.ui:ui",
            "androidx.compose.material3:material3",
            "androidx.room3:room3-runtime",
            // ML Kit, the OCR line.
            "com.google.mlkit:text-recognition",
            // The JVM modules' own: the network client, the sync engine's coroutines, serialization.
            "io.ktor:ktor-client-core",
            "com.squareup.okhttp3:okhttp",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core",
            "org.jetbrains.kotlinx:kotlinx-serialization-json",
            "org.jetbrains.kotlin:kotlin-stdlib",
            // The Day map's renderer (M9a): MapLibre Native.
            "org.maplibre.gl:android-sdk-opengl",
            // Secrets, barcodes, charts, photos, push.
            "com.google.crypto.tink:tink-android",
            "com.google.zxing:core",
            "com.patrykandpatrick.vico:compose",
            "io.coil-kt.coil3:coil",
            "com.google.firebase:firebase-messaging",
        )) {
            assertTrue("$expected is listed", expected in coordinates)
        }
        assertEquals("each library once", libraries.size, coordinates.size)
    }

    @Test
    fun `every library has its licence text bundled, or a link to its terms`() {
        for (library in libraries) {
            assertTrue("${library.coordinates} declares a licence", library.licenses.isNotEmpty())
            for (path in OpenSourceNotices.textPaths(library)) {
                assertTrue("${library.coordinates}: $path is bundled", !asset(path).isNullOrBlank())
            }
            for (license in library.licenses) {
                val texted = license.spdxId != null
                assertTrue("${library.coordinates}: ${license.name} has a text or a link", texted || license.url != null)
                assertTrue(
                    "${library.coordinates}: ${license.name} is Apache 2.0, has its own notice, or is linked",
                    license.spdxId == OpenSourceNotices.APACHE_2_0 || library.needsOwnNotice || license.url != null,
                )
            }
        }
        // The libraries whose licence names its copyright holder bring that notice.
        val ownNotices = libraries.filter { it.needsOwnNotice }.map { it.coordinates }
        assertEquals(
            setOf(
                "androidx.camera:camera-core",
                "androidx.datastore:datastore-preferences-external-protobuf",
                // Glance's own copy of Protocol Buffers (the widget, M13a), with protobuf's notice as DataStore's.
                "androidx.glance:glance-appwidget-external-protobuf",
                "org.checkerframework:checker-qual",
                // MapLibre Native and its gestures library, BSD 2-Clause (the Day map, M9a).
                "org.maplibre.gl:android-sdk-opengl",
                "org.maplibre.gl:maplibre-android-gestures",
                "org.slf4j:slf4j-api",
            ),
            ownNotices.toSet(),
        )
    }

    @Test
    fun `the typefaces' licences are the SIL Open Font License files iOS bundles, and Material Symbols' the Apache License`() {
        val ios =
            File(
                System.getProperty("clearlist.iosFonts")
                    ?: throw AssertionError("clearlist.iosFonts isn't set (app/build.gradle.kts sets it)"),
            )
        val families = listOf("IBMPlexSans", "IBMPlexMono", "Figtree", "DMSans", "Manrope", "JetBrainsMono")
        for (family in families) {
            val bundled = context.assets.open("licenses/fonts/OFL-$family.txt").use { it.readBytes() }
            assertArrayEquals("OFL-$family.txt", File(ios, "OFL-$family.txt").readBytes(), bundled)
            assertTrue(bundled.decodeToString().contains("SIL OPEN FONT LICENSE Version 1.1"))
        }
        assertEquals(asset(OpenSourceNotices.spdxPath(OpenSourceNotices.APACHE_2_0)), asset("licenses/material-symbols/LICENSE.txt"))
        assertTrue(asset("licenses/material-symbols/LICENSE.txt")!!.trimStart().startsWith("Apache License\n"))
    }
}

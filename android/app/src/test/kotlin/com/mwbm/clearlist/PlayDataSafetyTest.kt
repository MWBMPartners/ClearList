package com.mwbm.clearlist

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.network.ShareLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * docs/PLAY_DATA_SAFETY.md, the answers for Play's Data safety form, against the app as built: every permission the
 * merged manifest asks for (the app's, its modules' and its libraries') has its row and reason there, so a library or
 * feature that adds one fails here until the form's answers, and any Play declaration, are reconsidered.
 */
@Config(application = android.app.Application::class)
@RunWith(AndroidJUnit4::class)
class PlayDataSafetyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val doc: String by lazy {
        File(
            System.getProperty("clearlist.androidDocs")
                ?: throw AssertionError("clearlist.androidDocs isn't set (app/build.gradle.kts sets it)"),
            "PLAY_DATA_SAFETY.md",
        ).readText()
    }

    /** The doc's section [heading] starts with (`## 5. …`), up to the next `## `. */
    private fun section(heading: String): String {
        val start = doc.indexOf("\n## $heading")
        assertTrue("docs/PLAY_DATA_SAFETY.md has no \"## $heading\" section", start >= 0)
        val end = doc.indexOf("\n## ", start + 1).takeIf { it >= 0 } ?: doc.length
        return doc.substring(start, end)
    }

    /** The permissions the permissions table names: each row's first cell, a permission in backticks. */
    private val documented: Set<String> by lazy {
        Regex("""(?m)^\| `([A-Za-z0-9_.]+)`""")
            .findAll(section("5."))
            .map { it.groupValues[1] }
            .toSet()
    }

    private val requested: Set<String> by lazy {
        context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
            .toSet()
    }

    @Test
    fun `every permission in the merged manifest has its reason in the Data safety answers`() {
        // The manifest is the app's merged one: its modules' and its libraries' permissions are there too.
        val fromModulesAndLibraries =
            setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO", "com.google.android.c2dm.permission.RECEIVE")
        assertTrue(requested.containsAll(fromModulesAndLibraries))
        assertEquals("permissions with no row in docs/PLAY_DATA_SAFETY.md §5", emptySet<String>(), requested - documented)
    }

    @Test
    fun `the answers name the privacy policy the app links to`() {
        assertTrue(ShareLinks.PRIVACY in section("1."))
    }

    /** Find Receipts in Photos is iPhone-only (owner decision, §8.2): photos come through the photo picker, which needs none. */
    @Test
    fun `the app asks for no photo-library permission`() {
        val photoLibrary =
            setOf(
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_EXTERNAL_STORAGE",
            )
        assertEquals(emptySet<String>(), requested intersect photoLibrary)
    }
}

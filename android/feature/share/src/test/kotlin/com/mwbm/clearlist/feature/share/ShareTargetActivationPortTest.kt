package com.mwbm.clearlist.feature.share

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * iOS `ShareAndCycleTests.theActivationRuleLeavesPhotosAndFileLinksAlone`: the share target's activation rule (the share
 * extension's predicate on iOS; the activity's intent filter here) takes text, a web link and one PDF, and ignores a photo, a
 * screenshot, a file of another kind and a share of nothing.
 */
@RunWith(AndroidJUnit4::class)
class ShareTargetActivationPortTest {
    private val packages = ApplicationProvider.getApplicationContext<Context>().packageManager

    private fun offeredFor(type: String?): List<String> {
        val send = Intent(Intent.ACTION_SEND).also { if (type != null) it.setType(type) }
        return packages.queryIntentActivities(send, 0).map { it.activityInfo.name }
    }

    @Test
    fun `the activation rule leaves photos and file links alone`() {
        // What it takes: text, a web link, one PDF.
        for (type in listOf("text/plain", "text/uri-list", "application/pdf")) {
            assertEquals(type, listOf(ShareActivity::class.java.name), offeredFor(type))
        }
        // What it leaves alone: a photo, a screenshot, any image, other files, and nothing shared.
        for (type in listOf("image/jpeg", "image/png", "image/*", "video/mp4", "application/octet-stream", "application/zip")) {
            assertTrue(type, offeredFor(type).isEmpty())
        }
        assertTrue("nothing shared", offeredFor(null).isEmpty())
    }
}

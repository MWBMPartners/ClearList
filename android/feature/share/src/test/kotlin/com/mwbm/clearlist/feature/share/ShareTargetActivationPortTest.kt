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
 * extension's predicate on iOS; the activity's intent filter here) takes text, a web link and one PDF, and ignores a file of
 * another kind and a share of nothing.
 *
 * Photos and screenshots changed with the Smart Inbox (A-02): iOS's rule now takes `public.image` too (ClearlistShare/Info.plist,
 * S1-10), so the activity is offered images, and with smart filing off its sheet says so (iOS `SmartInboxShareModel.showOff`). The
 * iOS test still asserts the old rule (logged in docs/IOS_RECOMMENDED_CHANGES.md); what an image gets is tested in
 * `InboxShareViewModelTest`.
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
        // What it takes: text, a web link, one PDF, and (iOS's rule now, for the Smart Inbox) a photo or a screenshot.
        for (type in listOf("text/plain", "text/uri-list", "application/pdf", "image/jpeg", "image/png", "image/heic", "image/*")) {
            assertEquals(type, listOf(ShareActivity::class.java.name), offeredFor(type))
        }
        // What it leaves alone: other files, and nothing shared.
        for (type in listOf("video/mp4", "application/octet-stream", "application/zip")) {
            assertTrue(type, offeredFor(type).isEmpty())
        }
        assertTrue("nothing shared", offeredFor(null).isEmpty())
    }

    @Test
    fun `several files at once are offered for photos, pdfs and texts only`() {
        fun offeredForMany(type: String) =
            packages.queryIntentActivities(Intent(Intent.ACTION_SEND_MULTIPLE).setType(type), 0).map { it.activityInfo.name }
        for (type in listOf("image/png", "image/*", "application/pdf", "text/plain")) {
            assertEquals(type, listOf(ShareActivity::class.java.name), offeredForMany(type))
        }
        for (type in listOf("video/mp4", "application/zip", "text/uri-list")) assertTrue(type, offeredForMany(type).isEmpty())
    }
}

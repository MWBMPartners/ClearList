package com.mwbm.clearlist.feature.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BookingInbox
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream

/**
 * What a share's intent offers as a booking (M9b design §1.12): text, or one PDF from another app's provider, never one of this
 * app's own files, which a hostile sender could name to have them read and sent (the share activity is exported and reads with
 * the app's own access).
 */
@RunWith(AndroidJUnit4::class)
class SharedIntentTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

    private fun pdf(uri: String): SharedPdf? =
        SharedIntent
            .booking(
                Intent(Intent.ACTION_SEND).setType(SharedIntent.PDF_TYPE).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri)),
                resolver,
                OWN,
            ).pdf

    @Test
    fun `a pdf from another app is taken, and from another profile`() {
        assertNotNull(pdf("content://com.android.providers.downloads.documents/document/42"))
        // A work profile's share reaches the app with its user id in the authority.
        assertNotNull(pdf("content://10@com.android.providers.media.documents/document/7"))
    }

    @Test
    fun `none of the app's own files is taken, however its authority is written`() {
        for (uri in listOf(
            "content://$OWN.exports/secret.csv",
            "content://$OWN.androidx-startup/x",
            // The resolver drops the user id before it finds the provider: these are the app's own provider too.
            "content://0@$OWN.exports/secret.csv",
            "content://10@0@$OWN.exports/secret.csv",
            "content://COM.MWBM.CLEARLIST.exports/secret.csv",
            "content:///secret.pdf",
            "file:///data/data/$OWN/files/booking-inbox/x.pdf",
        )) {
            assertNull(uri, pdf(uri))
        }
    }

    @Test
    fun `a text share offers its text, and no pdf`() {
        val shared =
            SharedIntent.booking(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Booking ZT4821"),
                resolver,
                OWN,
            )
        assertEquals("Booking ZT4821", shared.text)
        assertNull(shared.pdf)
        assertNull(SharedIntent.booking(Intent(Intent.ACTION_VIEW), resolver, OWN).pdf)
    }

    /**
     * A sender need not say a file's size (`OpenableColumns.SIZE` is null here): the read itself stops past 10,000,000 bytes, so no
     * share can fill the app's memory or the inbox (iOS's extension refuses a file over 10 MB, M9b §1.12).
     */
    @Test
    fun `a pdf whose sender says no size is still read only up to ten megabytes`() =
        runTest {
            fun shared(size: Int): SharedPdf {
                val uri = Uri.parse("content://com.android.providers.downloads.documents/document/$size")
                shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(ByteArray(size)))
                return SharedPdf.of(uri, resolver)
            }
            val over = shared(BookingInbox.MAX_PDF_BYTES + 1)
            assertNull(over.size)
            assertFalse("nothing said it was too large", over.isTooLarge)
            assertNull("the read stops past the limit", over.read())
            val limit = shared(BookingInbox.MAX_PDF_BYTES)
            assertEquals(BookingInbox.MAX_PDF_BYTES, limit.read()?.size)
            assertEquals(SharedPdf.DEFAULT_NAME, limit.name)
        }

    private companion object {
        const val OWN = "com.mwbm.clearlist"
    }
}

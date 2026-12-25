package com.mwbm.clearlist.feature.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxShareInput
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
            "content://LTD.MWBMPARTNERS.CLEARLIST.exports/secret.csv",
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

    // The Smart Inbox's view of a share (A-02): every item it carries, and only another app's content.

    private fun inputs(intent: Intent) = SharedIntent.inboxInputs(intent, resolver, OWN)

    private fun stream(input: InboxShareInput) = input as InboxShareInput.Stream

    @Test
    fun `smart filing reads text, a link and a title`() {
        val shared =
            inputs(
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://example.com/a")
                    .putExtra(Intent.EXTRA_SUBJECT, "A page"),
            )
        assertEquals(listOf<InboxShareInput>(InboxShareInput.Text("https://example.com/a", "A page")), shared)
    }

    @Test
    fun `smart filing reads a screenshot's stream with its type and name`() {
        val uri = Uri.parse("content://media/external/images/media/9")
        shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
        val shared =
            inputs(
                Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, "a caption"),
            )
        // The caption isn't a second item: on iOS it isn't an attachment either.
        val only = stream(shared.single())
        assertEquals("image/png", only.mimeType)
        assertEquals("9", only.name)
        assertEquals(3, only.open()?.use { it.readBytes().size })
    }

    @Test
    fun `smart filing reads every stream of a multiple share once`() {
        val one = Uri.parse("content://media/external/images/media/1")
        val two = Uri.parse("content://media/external/images/media/2")
        val shared =
            inputs(
                Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("image/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(one, two, one)),
            )
        assertEquals(listOf("1", "2"), shared.map { stream(it).name })
    }

    @Test
    fun `smart filing never opens the app's own files or a file path`() {
        for (uri in listOf(
            "content://$OWN.exports/secret.csv",
            "content://0@$OWN.exports/secret.csv",
            "file:///data/data/$OWN/files/x.png",
        )) {
            val shared = inputs(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, Uri.parse(uri)))
            assertNull(uri, stream(shared.single()).open())
        }
    }

    @Test
    fun `smart filing reads nothing from another action`() {
        assertEquals(emptyList<InboxShareInput>(), inputs(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x")))
        assertEquals(emptyList<InboxShareInput>(), SharedIntent.inboxInputs(null, resolver, OWN))
    }

    @Test
    fun `today's flows take one text, link or pdf and nothing else`() {
        fun taken(
            action: String,
            type: String?,
        ) = SharedIntent.takenWithoutSmartFiling(Intent(action).also { if (type != null) it.setType(type) })
        assertEquals(true, taken(Intent.ACTION_SEND, "text/plain"))
        assertEquals(true, taken(Intent.ACTION_SEND, "text/uri-list"))
        assertEquals(true, taken(Intent.ACTION_SEND, "application/pdf"))
        assertEquals(false, taken(Intent.ACTION_SEND, "image/png"))
        assertEquals(false, taken(Intent.ACTION_SEND, "image/*"))
        assertEquals(false, taken(Intent.ACTION_SEND_MULTIPLE, "application/pdf"))
        assertEquals(false, taken(Intent.ACTION_SEND, null))
    }

    private companion object {
        const val OWN = "ltd.mwbmpartners.clearlist"
    }
}

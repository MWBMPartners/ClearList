package com.mwbm.clearlist.feature.receipts

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/**
 * Find Receipts in Photos' photo library on Android (MediaStore, the media permissions, ML Kit's read) against a
 * stand-in for MediaStore's provider: what it may read with which permission, the query it makes and how it reads
 * the rows, and a photo read at 1200 points.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class MediaStoreReceiptPhotoLibraryTest {
    /** MediaStore's images, as this test sets them: each row's id, date taken (or null) and date added. */
    class FakeMedia : ContentProvider() {
        var rows: List<Triple<Long, Long?, Long>> = emptyList()
        var query: Triple<String?, List<String>?, String?>? = null
        var file: File? = null
        var refuse = false

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            if (refuse) throw SecurityException("no access")
            query = Triple(selection, selectionArgs?.toList(), sortOrder)
            val cursor = MatrixCursor(projection)
            for ((id, taken, added) in rows) {
                cursor.addRow(
                    projection!!.map {
                        when (it) {
                            MediaStore.Images.Media._ID -> id
                            MediaStore.Images.Media.DATE_TAKEN -> taken
                            else -> added
                        }
                    },
                )
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

        override fun getType(uri: Uri): String = "image/png"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var media: FakeMedia
    private var read: Bitmap? = null
    private val library by lazy {
        MediaStoreReceiptPhotoLibrary(application) { bitmap ->
            read = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false)
            listOf(OcrFragment("TOTAL £2.85", 1f, null), OcrFragment("CARD", 1f, null))
        }
    }
    private val since = Instant.parse("2026-10-22T21:00:00Z")

    @Before
    fun provider() {
        media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
    }

    @Test
    fun `media access is iOS's authorized, picked photos its limited, and nothing asks or is denied`() {
        val shadow = shadowOf(application)
        assertEquals(PhotoLibraryAccess.NOT_DETERMINED, library.access(asked = false))
        assertEquals(PhotoLibraryAccess.DENIED, library.access(asked = true))
        shadow.grantPermissions(PhotoLibraryPermissions.READ_MEDIA_VISUAL_USER_SELECTED)
        assertEquals(PhotoLibraryAccess.LIMITED, library.access(asked = true))
        shadow.grantPermissions(PhotoLibraryPermissions.READ_MEDIA_IMAGES)
        assertEquals(PhotoLibraryAccess.AUTHORIZED, library.access(asked = true))
    }

    @Test
    fun `it asks MediaStore for the images taken or added since, and reads them newest first`() =
        runTest {
            val day = 86_400L
            media.rows =
                listOf(
                    Triple(7L, null, since.epochSecond + day),
                    Triple(8L, since.plusSeconds(2 * day).toEpochMilli(), since.epochSecond + 3 * day),
                    Triple(9L, Instant.parse("2025-01-01T00:00:00Z").toEpochMilli(), since.epochSecond + 4 * day),
                )
            val photos = library.recentPhotos(since, 20)
            assertEquals(
                listOf("content://media/external/images/media/8", "content://media/external/images/media/7"),
                photos.map { it.uri },
            )
            assertEquals(photos.map { it.uri }, photos.map { it.id })
            val (selection, args, sort) = media.query!!
            assertEquals("date_added >= ? OR datetaken >= ?", selection)
            assertEquals(listOf("${since.epochSecond}", "${since.toEpochMilli()}"), args)
            assertEquals("date_added DESC", sort)
            // Refused meanwhile: no photos.
            media.refuse = true
            assertTrue(library.recentPhotos(since, 20).isEmpty())
        }

    @Test
    fun `a photo is read fitted into 1200 by 1200, and one that won't open reads as nothing`() =
        runTest {
            val png = File(application.cacheDir, "receipt.png")
            png.outputStream().use { createBitmap(3000, 1500).compress(Bitmap.CompressFormat.PNG, 100, it) }
            media.file = png
            val photo = LibraryPhoto("p", "content://media/external/images/media/1", since)
            assertEquals(listOf("TOTAL £2.85", "CARD"), library.recognisedText(photo))
            assertEquals(1200 to 600, read!!.width to read!!.height)
            media.file = File(application.cacheDir, "missing.png")
            assertNull(library.recognisedText(photo))
        }
}

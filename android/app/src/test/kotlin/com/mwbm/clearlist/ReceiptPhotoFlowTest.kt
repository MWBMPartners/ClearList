package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.data.ReceiptPhotoLibrary
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptPhotosModule
import com.mwbm.clearlist.feature.receipts.ReceiptTextRecognizer
import com.mwbm.clearlist.feature.receipts.ReceiptsModule
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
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
import org.robolectric.shadows.ShadowActivity
import java.time.Instant
import javax.inject.Inject

/**
 * Find Receipts in Photos in the app, on its Hilt graph (M11h): with the setting on and the photo library never asked
 * for, Home asks for it with the media permissions for this Android; once allowed, the newest photo that reads like a
 * receipt shows as Home's receipt-detected card, whose Scan opens the scanner on that photo and reads it into Review
 * Receipt. Robolectric has no photo library and no ML Kit, so the library and the scanner's photos are this test's.
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class, ReceiptPhotosModule::class)
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ReceiptPhotoFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    private val receipt =
        LibraryPhoto("content://media/external/images/media/42", "content://media/external/images/media/42", Instant.now())

    /**
     * The library: never asked for, then what the person answers at the prompt (Robolectric answers a permission
     * request at once, with no prompt); one photo that reads like a till receipt.
     */
    private var answer = PhotoLibraryAccess.AUTHORIZED
    private val access: (Boolean) -> PhotoLibraryAccess = { asked -> if (asked) answer else PhotoLibraryAccess.NOT_DETERMINED }

    @BindValue
    @JvmField
    val library: ReceiptPhotoLibrary =
        object : ReceiptPhotoLibrary {
            override fun access(asked: Boolean): PhotoLibraryAccess = this@ReceiptPhotoFlowTest.access(asked)

            override suspend fun recentPhotos(
                since: Instant,
                limit: Int,
            ): List<LibraryPhoto> = listOf(receipt)

            override suspend fun recognisedText(photo: LibraryPhoto): List<String> =
                listOf("TESCO", "SUBTOTAL £2.85", "VAT", "TOTAL £2.85", "CARD")
        }

    /** What the scanner was asked to read. */
    private val loaded = mutableListOf<Uri>()

    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap {
                loaded += uri
                return createBitmap(8, 8)
            }

            override fun photo(bitmap: Bitmap): ReceiptPhoto =
                object : ReceiptPhoto {
                    override suspend fun uploadJpeg(): ByteArray? = null

                    override suspend fun recognisedLines(): List<OcrLine> =
                        listOf(OcrLine("TESCO", 1f), OcrLine("MILK 1.45", 0.98f), OcrLine("BREAD 1.40", 0.97f), OcrLine("TOTAL 2.85", 1f))
                }
        }

    @BindValue
    @JvmField
    val recognizer: ReceiptTextRecognizer = ReceiptTextRecognizer { emptyList() }

    @Inject lateinit var settings: AppSettings

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    /** The permission request the Activity made last, if any. */
    private fun lastRequest(): ShadowActivity.PermissionsRequest? {
        var request: ShadowActivity.PermissionsRequest? = null
        scenario!!.onActivity { request = shadowOf(it).lastRequestedPermission }
        return request
    }

    @Test
    fun `Home asks for the photos, then offers the receipt found, and Scan reads it into review`() {
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)
        }
        launch()
        waitFor { lastRequest() != null }
        val request = checkNotNull(lastRequest())
        assertEquals(PhotoLibraryPermissions.requested(Build.VERSION.SDK_INT), request.requestedPermissions.toList())

        // Allowed at the prompt: the receipt shows.
        waitFor { shows("Receipt detected") }
        assertTrue(shows("Found a receipt in your photos"))

        compose.onNode(hasText("Scan") and hasClickAction()).performClick()
        waitFor { shows("Review Receipt") }
        assertEquals(listOf(Uri.parse(receipt.uri)), loaded)
        assertTrue(!shows("Receipt detected"))
        assertEquals(listOf(receipt.id), settings[AppSetting.DISMISSED_RECEIPT_PHOTOS])
    }

    @Test
    fun `refused at the prompt, nothing is read or offered`() {
        answer = PhotoLibraryAccess.DENIED
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)
        }
        launch()
        waitFor { lastRequest() != null }
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(!shows("Receipt detected"))
        assertEquals(null, settings[AppSetting.LAST_RECEIPT_DETECTION_DATE])
    }

    @Test
    fun `with Find Receipts in Photos off, Home never asks`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        launch()
        waitFor { shows("Lists") }
        compose.waitForIdle()
        assertEquals(null, lastRequest())
        assertTrue(!shows("Receipt detected"))
    }
}

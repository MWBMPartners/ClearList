package com.mwbm.clearlist.feature.itemdetail

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.mwbm.clearlist.core.featureslogic.ItemPhoto
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject

/** Turns a picked image into the photo an item keeps (iOS `receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)`). */
public fun interface ItemPhotoEncoder {
    /** The JPEG to store for the image at [uri], or null when it can't be read. Runs off the main thread. */
    public suspend fun encode(uri: Uri): ByteArray?
}

/**
 * [ItemPhotoEncoder] with the platform's decoder: the image turned upright (its EXIF orientation, as `UIImage`
 * draws it), its longest side brought down to 1600 px ([ItemPhoto.targetSize]), then JPEG at 85% and lower until
 * it fits in a megabyte ([ItemPhoto.qualities]).
 */
public class JpegItemPhotoEncoder
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : ItemPhotoEncoder {
        override suspend fun encode(uri: Uri): ByteArray? =
            withContext(Dispatchers.Default) {
                try {
                    encode(context.contentResolver, uri)
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }

        private fun encode(
            resolver: ContentResolver,
            uri: Uri,
        ): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            // Reading only the bounds decodes no bitmap: the size is in the options.
            (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val orientation =
                resolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                } ?: ExifInterface.ORIENTATION_NORMAL
            val turned = orientation in TURNED
            val (shownWidth, shownHeight) = if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
            val (width, height) = ItemPhoto.targetSize(shownWidth, shownHeight)

            // Decode at the largest power-of-two reduction that still covers the target, then scale exactly.
            var sample = 1
            while (shownWidth / (sample * 2) >= width && shownHeight / (sample * 2) >= height) sample *= 2
            val decoded =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: return null
            val upright = upright(decoded, orientation, width, height)
            return try {
                compressed(upright)
            } finally {
                if (upright !== decoded) upright.recycle()
                decoded.recycle()
            }
        }

        /** [bitmap] turned as its EXIF [orientation] says and scaled to exactly [width] × [height]. */
        private fun upright(
            bitmap: Bitmap,
            orientation: Int,
            width: Int,
            height: Int,
        ): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.setRotate(-90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            }
            val turned = orientation in TURNED
            val sourceWidth = if (turned) bitmap.height else bitmap.width
            val sourceHeight = if (turned) bitmap.width else bitmap.height
            matrix.postScale(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
            if (matrix.isIdentity) return bitmap
            val drawn = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            // Rounding can leave the turned bitmap a pixel off the target.
            return if (drawn.width == width && drawn.height == height) {
                drawn
            } else {
                drawn.scale(width, height).also { if (it !== drawn) drawn.recycle() }
            }
        }

        /** The first of [ItemPhoto.qualities] whose JPEG fits [ItemPhoto.MAX_BYTES]; the lowest whatever its size. */
        private fun compressed(bitmap: Bitmap): ByteArray? {
            var data: ByteArray? = null
            for (quality in ItemPhoto.qualities) {
                val out = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
                data = out.toByteArray()
                if (data.size <= ItemPhoto.MAX_BYTES) return data
            }
            return data
        }

        private companion object {
            /** EXIF orientations that swap width and height. */
            val TURNED =
                setOf(
                    ExifInterface.ORIENTATION_TRANSPOSE,
                    ExifInterface.ORIENTATION_ROTATE_90,
                    ExifInterface.ORIENTATION_TRANSVERSE,
                    ExifInterface.ORIENTATION_ROTATE_270,
                )
        }
    }

/** The photo encoder Item Details uses. */
@Module
@InstallIn(SingletonComponent::class)
internal interface ItemDetailModule {
    @Binds
    fun itemPhotoEncoder(encoder: JpegItemPhotoEncoder): ItemPhotoEncoder
}

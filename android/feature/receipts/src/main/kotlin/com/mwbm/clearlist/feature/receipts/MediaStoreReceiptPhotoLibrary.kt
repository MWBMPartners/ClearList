package com.mwbm.clearlist.feature.receipts

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import com.mwbm.clearlist.core.data.ReceiptPhotoLibrary
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.MediaRow
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions
import com.mwbm.clearlist.core.featureslogic.RecentPhotos
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import javax.inject.Inject

/**
 * The photo library as Find Receipts in Photos reads it (iOS `PHPhotoLibrary`, `PHAsset.fetchAssets`,
 * `PHImageManager.requestImage` and Vision's fast read): the media permissions this app holds, MediaStore's images of
 * the last days (only the picked ones under Android 14's "Select photos", as iOS's limited library), and each photo's
 * text, read by ML Kit from the photo fitted into 1200 × 1200.
 */
public class MediaStoreReceiptPhotoLibrary
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val recognizer: ReceiptTextRecognizer,
    ) : ReceiptPhotoLibrary {
        override fun access(asked: Boolean): PhotoLibraryAccess {
            val granted =
                PhotoLibraryPermissions.requested(Build.VERSION.SDK_INT).filterTo(HashSet()) {
                    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                }
            return PhotoLibraryPermissions.access(Build.VERSION.SDK_INT, granted, asked)
        }

        override suspend fun recentPhotos(
            since: Instant,
            limit: Int,
        ): List<LibraryPhoto> = withContext(Dispatchers.IO) { RecentPhotos.pick(rows(context.contentResolver, since), since, limit) }

        override suspend fun recognisedText(photo: LibraryPhoto): List<String>? {
            val bitmap =
                withContext(Dispatchers.IO) {
                    try {
                        ReceiptBitmaps
                            .decodeAtLeast(
                                context.contentResolver,
                                Uri.parse(photo.uri),
                                DETECTION_SIDE,
                            )?.fittedInto(DETECTION_SIDE)
                    } catch (_: IOException) {
                        null
                    } catch (_: SecurityException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                } ?: return null
            return try {
                recognizer.recognise(bitmap).map { it.text }
            } finally {
                bitmap.recycle()
            }
        }

        internal companion object {
            /** iOS `targetSize: CGSize(width: 1200, height: 1200)`, `.aspectFit`. */
            const val DETECTION_SIDE = 1200

            private val COLLECTION: Uri =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }

            /**
             * Every image added since [since] or taken since then, as MediaStore lists it (newest first): when it was
             * taken (EXIF, null for a picture with none) and when it was added. A refused permission reads as none.
             */
            fun rows(
                resolver: ContentResolver,
                since: Instant,
            ): List<MediaRow> {
                val projection =
                    arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED)
                val selection = "${MediaStore.Images.Media.DATE_ADDED} >= ? OR ${MediaStore.Images.Media.DATE_TAKEN} >= ?"
                val args = arrayOf(since.epochSecond.toString(), since.toEpochMilli().toString())
                val cursor =
                    try {
                        resolver.query(COLLECTION, projection, selection, args, "${MediaStore.Images.Media.DATE_ADDED} DESC")
                    } catch (_: SecurityException) {
                        null
                    } ?: return emptyList()
                return cursor.use {
                    val id = it.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val taken = it.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                    val added = it.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                    buildList {
                        while (it.moveToNext()) {
                            add(
                                MediaRow(
                                    uri = ContentUris.withAppendedId(COLLECTION, it.getLong(id)).toString(),
                                    takenAtMillis = if (it.isNull(taken)) null else it.getLong(taken),
                                    addedAtSeconds = it.getLong(added),
                                ),
                            )
                        }
                    }
                }
            }

            /** The bitmap scaled to fit [side] × [side] (iOS `.aspectFit` at the target size), never larger than it was. */
            fun Bitmap.fittedInto(side: Int): Bitmap {
                val longest = maxOf(width, height)
                if (longest <= side) return this
                val scale = side.toDouble() / longest
                return scale((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1)).also {
                    if (it !== this) recycle()
                }
            }
        }
    }

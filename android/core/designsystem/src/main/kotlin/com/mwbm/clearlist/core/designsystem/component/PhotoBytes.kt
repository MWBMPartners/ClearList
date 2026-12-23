package com.mwbm.clearlist.core.designsystem.component

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream

/** The turn and mirroring an EXIF [orientation] asks for; the identity for an upright or unknown one. */
public fun exifMatrix(orientation: Int): Matrix {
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
    return matrix
}

/** The first of [qualities] whose JPEG fits [maxBytes]; the last one made whatever its size. */
public fun Bitmap.jpegWithin(
    qualities: Iterable<Int>,
    maxBytes: Int,
): ByteArray? {
    var data: ByteArray? = null
    for (quality in qualities) {
        val out = ByteArrayOutputStream()
        if (!compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
        data = out.toByteArray()
        if (data.size <= maxBytes) return data
    }
    return data
}

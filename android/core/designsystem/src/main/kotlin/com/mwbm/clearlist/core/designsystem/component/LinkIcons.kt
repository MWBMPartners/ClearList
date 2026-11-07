package com.mwbm.clearlist.core.designsystem.component

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decoded link favicons, shared by every row and Item Details. A 32 KiB icon can be a huge image, so an icon is read
 * for its size first and decoded at most the size it is drawn at, off the main thread, and kept per icon in a small
 * cache that outlives recomposition (a recycled row finds its icon at once instead of decoding again).
 */
public object LinkIcons {
    /** Icons kept; each is at most ~20 dp square, so the cache stays well under a megabyte at any density. */
    private const val CAPACITY = 64

    private data class Key(
        val source: String,
        val px: Int,
    )

    private val cache = LruCache<Key, ImageBitmap>(CAPACITY)

    /**
     * The icon in [bytes] decoded to fit [maxPx] on its longest side: sampled while decoding by a power of two, then
     * scaled down to [maxPx] if that still left it larger. Null when it isn't an image.
     */
    public fun decode(
        bytes: ByteArray,
        maxPx: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0 || maxPx <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= maxPx) sample *= 2
        val decoded =
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
        val side = maxOf(decoded.width, decoded.height)
        if (side <= maxPx) return decoded
        val fitted =
            Bitmap.createScaledBitmap(
                decoded,
                if (decoded.width >= decoded.height) maxPx else (decoded.width.toLong() * maxPx / side).toInt().coerceAtLeast(1),
                if (decoded.height > decoded.width) maxPx else (decoded.height.toLong() * maxPx / side).toInt().coerceAtLeast(1),
                true,
            )
        if (fitted !== decoded) decoded.recycle()
        return fitted
    }

    /** The cached icon for [source] at [maxPx], if it has been decoded. */
    public fun cached(
        source: String,
        maxPx: Int,
    ): ImageBitmap? = cache.get(Key(source, maxPx))

    /**
     * The icon for [source] (the icon's base64, identifying it) at [maxPx]: the cached one, else decoded from [bytes]
     * and cached. Call off the main thread. The same instance answers every later call.
     */
    public fun load(
        source: String,
        maxPx: Int,
        bytes: () -> ByteArray?,
    ): ImageBitmap? {
        val key = Key(source, maxPx)
        cache.get(key)?.let { return it }
        val image = bytes()?.let { decode(it, maxPx) }?.asImageBitmap() ?: return null
        cache.put(key, image)
        return image
    }

    /** Empties the cache (tests). */
    public fun clear() {
        cache.evictAll()
    }
}

/**
 * The favicon [source] (its base64; null for none) drawn [sizeDp] square: from [LinkIcons]' cache at once when it is
 * there, else null until it has been decoded off the main thread.
 */
@Composable
public fun rememberLinkIcon(
    source: String?,
    sizeDp: Int,
    bytes: () -> ByteArray?,
): ImageBitmap? {
    val px = (sizeDp * LocalDensity.current.density).toInt().coerceAtLeast(1)
    val initial = remember(source, px) { source?.let { LinkIcons.cached(it, px) } }
    val icon by produceState(initial, source, px) {
        value =
            if (source == null) {
                null
            } else {
                LinkIcons.cached(source, px) ?: withContext(Dispatchers.Default) { LinkIcons.load(source, px, bytes) }
            }
    }
    return icon
}

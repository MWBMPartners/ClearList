package com.mwbm.clearlist

import android.os.Bundle

/**
 * What a debug build reads from the intent that starts it, as the iOS debug build reads its launch arguments
 * (inventory §6: `-ClearlistStyle`, `-clearlist.colorScheme`, `-ClearlistGallery`): a style, Light or Dark, and the
 * style gallery's lists. A release build reads nothing (its implementation is a no-op).
 */
interface LaunchArguments {
    suspend fun apply(extras: Bundle?)
}

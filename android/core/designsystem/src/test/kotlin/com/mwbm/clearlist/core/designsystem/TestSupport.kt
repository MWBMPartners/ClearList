package com.mwbm.clearlist.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.File
import java.util.Locale

/** "#RRGGBB" for an opaque colour, as the Swift sources write them. */
fun Color.hex(): String {
    val argb = toArgb()
    check(argb ushr 24 == 0xFF) { "not opaque: $this" }
    return "#%06X".format(Locale.ROOT, argb and 0xFFFFFF)
}

/** A file or folder of the iOS app in this repository (tests run from the module's folder, android/core/designsystem). */
fun iosSource(path: String): File {
    val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
    var dir: File? = start
    while (dir != null) {
        val candidate = File(dir, "ios/$path")
        if (candidate.exists()) return candidate
        dir = dir.parentFile
    }
    error("ios/$path not found above $start")
}

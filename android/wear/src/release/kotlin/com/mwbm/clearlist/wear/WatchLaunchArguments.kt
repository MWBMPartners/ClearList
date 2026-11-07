package com.mwbm.clearlist.wear

import android.os.Bundle

/** A release build reads no launch arguments (the debug build's gallery, src/debug). */
object WatchLaunchArguments {
    @Suppress("UNUSED_PARAMETER")
    suspend fun apply(
        extras: Bundle?,
        graph: WatchGraph,
    ) = Unit
}

package com.mwbm.clearlist.wear.standalone

import android.content.Context

/** How the watch gets its lists (docs/widgets/DESIGN.md W42, §8.6). */
enum class WatchMode {
    /** With the phone's ClearList over the Data Layer: today's behaviour, and the only one while the build's switch is off. */
    PAIRED,

    /** Signed in on the watch itself, reading and writing through the server. */
    STANDALONE,
}

object WatchModes {
    /**
     * `STANDALONE` only when the build's switch is on ([switchOn], `BuildConfig.WATCH_STANDALONE`), no node has the phone app's capability
     * ([phoneInstalled]) and the person chose "Use Without a Phone" ([chose]). Anything else is `PAIRED`, and with the switch off a watch
     * with no phone shows "Open ClearList on your phone to sync" and nothing else changes.
     */
    fun resolve(
        switchOn: Boolean,
        phoneInstalled: Boolean,
        chose: Boolean,
    ): WatchMode = if (switchOn && !phoneInstalled && chose) WatchMode.STANDALONE else WatchMode.PAIRED
}

/** The person's choice of "Use Without a Phone", kept on the watch. */
class WatchModeChoice(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("watch_mode", Context.MODE_PRIVATE)

    var choseWithoutPhone: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) = prefs.edit().putBoolean(KEY, value).apply()

    private companion object {
        const val KEY = "chose_without_phone"
    }
}

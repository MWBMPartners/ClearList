package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalizedError

/**
 * What a person is told when something fails (iOS `ErrorText`, ios/Clearlist/UtilitiesErrorText.swift; readability audit
 * M10). The app's own errors are written for people ([LocalizedError]), so they're shown as they are; anything else (a
 * dropped connection, a system, parsing or decoding error) reads as one plain sentence, never as
 * "java.net.UnknownHostException: …". Only the error's class name goes to [log], never its text, which can hold a host, a path or a person's words.
 */
public object ErrorText {
    /** What's shown for an error that wasn't written for people. */
    public const val CONNECTION: String = "Check your connection and try again."

    /** The plain sentence for a failure on the phone itself, where the connection isn't the cause (a file not written). */
    public const val TRY_AGAIN: String = "Try again."

    /**
     * Where an error shown as a plain sentence is noted, as its class only (GDPR sweep DEV-09). The JVM modules
     * have no log of their own, so the app sets this to Android's at launch; tests leave it quiet.
     */
    @Volatile
    public var log: (String) -> Unit = {}

    /**
     * [error]'s own words when the app wrote them for people (a [LocalizedError] with a message; iOS: a `LocalizedError`
     * with an `errorDescription`), otherwise [fallback]. [SupabaseError.DecodingFailed] carries a parser's text, so it
     * reads as [fallback] too.
     */
    public fun message(
        error: Throwable,
        fallback: String = CONNECTION,
    ): String {
        val own = if (error is LocalizedError && error !is SupabaseError.DecodingFailed) error.message else null
        if (!own.isNullOrBlank()) return own
        log("Shown as \"$fallback\": ${error.javaClass.name}")
        return fallback
    }
}

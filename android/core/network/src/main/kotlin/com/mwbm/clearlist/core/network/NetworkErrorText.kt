package com.mwbm.clearlist.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException

/**
 * A request that got no reply, worded as iOS shows one (`URLError.localizedDescription`): Apple's text for the
 * nearest `NSURLError`. A phone without a connection can't resolve the server's name, so an unknown host reads as
 * being offline (`NSURLErrorNotConnectedToInternet`), which is what iOS says then.
 */
public object NetworkErrorText {
    public const val OFFLINE: String = "The Internet connection appears to be offline."
    public const val TIMED_OUT: String = "The request timed out."
    public const val CANNOT_CONNECT: String = "Could not connect to the server."
    public const val CONNECTION_LOST: String = "The network connection was lost."

    public fun of(error: IOException): String =
        when (error) {
            is UnknownHostException -> OFFLINE
            // SocketTimeoutException, and OkHttp's call timeout.
            is InterruptedIOException -> TIMED_OUT
            is ConnectException -> CANNOT_CONNECT
            else -> CONNECTION_LOST
        }
}

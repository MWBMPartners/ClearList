package com.mwbm.clearlist.core.network

import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps an invite this device is sending from coming straight back as a join
 * (iOS `OutgoingShare`). A clearl1st.mwbm.io link is an App Link: a share
 * target can hand it back to ClearList while the share sheet is still up.
 * The token is ignored until shortly after the sheet closes.
 */
public class OutgoingShare {
    public companion object {
        /** How long after the share sheet closes an echo is still ignored. */
        public val RELEASE_DELAY: Duration = 2.seconds
    }

    /** What to put in the share sheet, and the token to release once it closes. */
    public data class Prepared(
        /** The message, then the link on its own line; shared as text so no app treats it as a link to open. */
        val text: String,
        val token: String?,
    )

    private val suppressed = HashSet<String>()

    @Synchronized
    public fun isSuppressed(token: String): Boolean = token in suppressed

    @Synchronized
    public fun suppress(token: String) {
        suppressed += token
    }

    @Synchronized
    public fun release(token: String) {
        suppressed -= token
    }

    /** The join token from [link] when it is a real incoming invite; null for one this device is sending. */
    public fun incomingToken(link: String): String? = ShareLinks.joinToken(link)?.takeUnless { isSuppressed(it) }

    /** Starts a share of [url]: suppresses its invite token, if any, and builds the text to share. */
    public fun prepare(
        url: String,
        message: String,
    ): Prepared {
        val token = ShareLinks.joinToken(url)
        token?.let(::suppress)
        return Prepared("$message\n$url", token)
    }

    /** Call when the share sheet closes: releases [prepared]'s token after [RELEASE_DELAY]. */
    public suspend fun finished(prepared: Prepared) {
        val token = prepared.token ?: return
        delay(RELEASE_DELAY)
        release(token)
    }
}

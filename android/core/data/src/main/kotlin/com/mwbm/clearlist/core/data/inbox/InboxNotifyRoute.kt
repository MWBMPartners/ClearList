package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/*
 * What a tapped Smart Inbox push asks for (CONTRACT section 16.6; iOS `InboxNotifyRoute` and `InboxBackgroundRefresh`,
 * ServicesInboxNotify.swift): the inbox sheet, and for one urgent alert the import it names. The server sends a count and a kind
 * only (`inbox`: digest | urgent), plus an opaque `importID` for one urgent alert. Nothing here reads or logs a document's text.
 */

/** A tapped digest or urgent alert. */
public data class InboxNotifyRoute(
    /** `digest` or `urgent`. */
    val kind: String,
    /** The import an urgent alert names (lower case), else null. */
    val importId: String?,
) {
    public companion object {
        /** FCM's data key for the kind (the APNs payload's `inbox`). */
        public const val KIND_KEY: String = "inbox"

        /** FCM's data key for the import (the APNs payload's `importID`). */
        public const val IMPORT_ID_KEY: String = "importID"

        /** Null unless the data is a Smart Inbox push (`inbox`: digest | urgent). A list alert keeps its own route. */
        public fun of(data: Map<String, String?>): InboxNotifyRoute? {
            val kind = data[KIND_KEY]?.takeIf { it == "digest" || it == "urgent" } ?: return null
            return InboxNotifyRoute(kind, data[IMPORT_ID_KEY]?.let(Ids::parse)?.let(Ids::wire))
        }
    }
}

/**
 * The pending request, as iOS keeps it in the defaults: the shell opens the sheet whether the app was running or launching, and
 * one tap opens it once.
 */
public class InboxNotifyRequests {
    private val request = MutableStateFlow<InboxNotifyRoute?>(null)

    /** The pending request, for the shell to observe. */
    public val pending: StateFlow<InboxNotifyRoute?> get() = request.asStateFlow()

    public fun store(route: InboxNotifyRoute) {
        request.value = route
    }

    /** The pending request, once: it is cleared, so one tap opens the inbox once. */
    public fun consume(): InboxNotifyRoute? = request.getAndUpdate { null }
}

/** The background pull of inbox state, which applies approved items while the app is closed (iOS `InboxBackgroundRefresh`). */
public object InboxBackgroundRefresh {
    /** The earliest the system is asked to run it again, in seconds; it decides the real time. */
    public const val INTERVAL_SECONDS: Long = 4 * 60 * 60

    /** The pull itself: nothing unless smart filing is on and a signed-in account is active. True when it ran. */
    public suspend fun pull(
        enabled: Boolean,
        scope: String?,
        refresh: suspend () -> Unit,
    ): Boolean {
        if (!enabled || scope.isNullOrEmpty() || scope == "guest") return false
        refresh()
        return true
    }
}

/**
 * Content-free display (CONTRACT section 16.6): an inbox push says only how many items need a look. The count is read from the
 * server's own body ("3 items need a look") and the words are this app's, so nothing else a message carries (a merchant, a
 * place, an amount) is ever shown.
 */
public object InboxNotifyDisplay {
    private val BODY = Regex("^([0-9]{1,5}) items? needs? a look$")

    /** The count of a push's body, or null when the body isn't exactly the server's count sentence. */
    public fun count(body: String?): Int? =
        body
            ?.let {
                BODY
                    .matchEntire(it.trim())
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
            }?.takeIf { it > 0 }
}

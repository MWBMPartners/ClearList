package com.mwbm.clearlist.core.network.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

/*
 * Smart Inbox notification preferences (CONTRACT section 16.6; iOS `InboxNotifyPrefs`, `InboxNotifyAPI` and `InboxNotifyModel`,
 * ServicesInboxNotify.swift): the digest and urgent-alert switches the server keeps (`inbox_get_notify_prefs`,
 * `inbox_set_notify_prefs`). Nothing here reads or logs a document's text.
 */

/** The notification preferences the server answers. */
public data class InboxNotifyPrefs(
    val digest: Boolean = false,
    /** "HH:MM", in the account's time zone. */
    val digestTime: String = "08:00",
    val urgentAlerts: Boolean = true,
    val timeZone: String? = null,
) {
    public companion object {
        /** The preferences in an answer's body, or null when it isn't an object. Defaults stand where a key is missing or wrong. */
        public fun parse(body: String): InboxNotifyPrefs? {
            val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null

            fun text(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

            fun flag(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            return InboxNotifyPrefs(
                digest = flag("digest") ?: false,
                digestTime = text("digest_time")?.takeIf { parseTime(it) != null } ?: "08:00",
                urgentAlerts = flag("urgent_alerts") ?: true,
                timeZone = text("time_zone"),
            )
        }

        /** Hour and minute of "HH:MM", or null. */
        public fun parseTime(text: String): Pair<Int, Int>? {
            val parts = text.split(":")
            if (parts.size != 2 || parts[0].length != 2 || parts[1].length != 2) return null
            if (!(parts[0] + parts[1]).all { it in '0'..'9' }) return null
            val hour = parts[0].toInt()
            val minute = parts[1].toInt()
            return if (hour in 0..23 && minute in 0..59) hour to minute else null
        }

        public fun text(
            hour: Int,
            minute: Int,
        ): String = "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    }
}

/** The two preference RPCs. [transport] is the seam: the app posts through the user's session, a test passes a fake. */
public class InboxNotifyApi(
    private val transport: InboxTransport,
) {
    private suspend fun call(
        name: String,
        body: JsonObject,
    ): InboxNotifyPrefs {
        val answer =
            try {
                transport.rpc(name, body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return InboxNotifyPrefs.parse(answer.body) ?: throw InboxApiError.Malformed
    }

    public suspend fun get(): InboxNotifyPrefs = call("inbox_get_notify_prefs", JsonObject(emptyMap()))

    /** Only the keys named change (`digest`, `urgent_alerts`, `digest_time`). */
    public suspend fun set(patch: JsonObject): InboxNotifyPrefs = call("inbox_set_notify_prefs", buildJsonObject { put("p_prefs", patch) })
}

/** What Settings shows and does for the digest and urgent alerts (iOS `InboxNotifyModel`). */
public class InboxNotifyModel(
    private val api: InboxNotifyApi,
) {
    public var prefs: InboxNotifyPrefs = InboxNotifyPrefs()
        private set
    public var isLoaded: Boolean = false
        private set
    public var isSaving: Boolean = false
        private set
    public var message: String? = null
        private set

    public suspend fun load() {
        try {
            adopt(api.get())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = READ_FAILED
        }
    }

    public suspend fun setDigest(on: Boolean): Unit = run { put("digest", on) }

    public suspend fun setUrgentAlerts(on: Boolean): Unit = run { put("urgent_alerts", on) }

    public suspend fun setDigestTime(
        hour: Int,
        minute: Int,
    ): Unit = run { put("digest_time", InboxNotifyPrefs.text(hour, minute)) }

    private suspend fun run(patch: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        isSaving = true
        message = null
        try {
            adopt(api.set(buildJsonObject(patch)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = SAVE_FAILED
        } finally {
            isSaving = false
        }
    }

    private fun adopt(value: InboxNotifyPrefs) {
        prefs = value
        isLoaded = true
        message = null
    }

    public companion object {
        public const val READ_FAILED: String = "ClearList couldn't read your notification settings."
        public const val SAVE_FAILED: String = "ClearList couldn't save that. Check your connection and try again."
    }
}

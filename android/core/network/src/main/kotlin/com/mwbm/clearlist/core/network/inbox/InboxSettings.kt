package com.mwbm.clearlist.core.network.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

/*
 * The Smart Inbox settings as the device reads and writes them (iOS `InboxSettings`, `InboxSettingsAPI` and `InboxSettingsModel`,
 * ServicesInboxSettings.swift; S1-12, CONTRACT section 11). Four RPCs, each answering the whole settings object:
 * `inbox_get_settings`, `inbox_set_settings`, `inbox_grant_consent` and `inbox_revoke_consent`. The device switch that gates uploads
 * follows the server's `smart_filing`, so another device's change reaches this one when Settings opens. Nothing here logs a body.
 */

/** The settings object the server answers. */
public data class InboxSettings(
    val smartFiling: Boolean = false,
    /** `instant` or `overnight`. */
    val defaultLane: String = "instant",
    val autoFile: Boolean = false,
    /** How long originals are kept after an import is filed or dismissed: 0, 30 or 90 (D7). 30 when the server says nothing. */
    val retentionDays: Int = 30,
    /** Consent to the current policy is in force. */
    val consentGiven: Boolean = false,
    val consentCurrentVersion: Int? = null,
    /** The server's feature flags for this account. A missing flag reads as on (an older server has none). */
    val ingestAvailable: Boolean = true,
    val autoFileAvailable: Boolean = true,
) {
    public companion object {
        /** What the server accepts for `retention_days`. */
        public val RETENTION_CHOICES: List<Int> = listOf(0, 30, 90)

        private val LANES = listOf("instant", "overnight")

        /** The settings in an answer's body, or null when it isn't an object. Safe defaults stand where a key is missing or wrong. */
        public fun parse(body: String): InboxSettings? {
            val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null

            fun flag(
                source: JsonObject?,
                key: String,
            ): Boolean? = (source?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

            val consent = obj["consent"] as? JsonObject
            val flags = obj["flags"] as? JsonObject
            return InboxSettings(
                smartFiling = flag(obj, "smart_filing") ?: false,
                defaultLane =
                    (obj["default_lane"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it in LANES } ?: "instant",
                autoFile = flag(obj, "auto_file") ?: false,
                retentionDays =
                    (obj["retention_days"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in RETENTION_CHOICES } ?: 30,
                consentGiven = flag(consent, "given") ?: false,
                consentCurrentVersion = (consent?.get("current_version") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull,
                ingestAvailable = flag(flags, "ingest") ?: true,
                autoFileAvailable = flag(flags, "auto_file") ?: true,
            )
        }
    }
}

/** The settings RPCs. [transport] is the seam: the app posts through the user's session, a test passes a fake. */
public class InboxSettingsApi(
    private val transport: InboxTransport,
) {
    private suspend fun call(
        name: String,
        body: JsonObject,
    ): InboxSettings {
        val answer =
            try {
                transport.rpc(name, body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return InboxSettings.parse(answer.body) ?: throw InboxApiError.Malformed
    }

    public suspend fun get(): InboxSettings = call("inbox_get_settings", JsonObject(emptyMap()))

    /** Only the keys named change (`smart_filing`, `default_lane`, `auto_file`, `retention_days`). */
    public suspend fun set(patch: JsonObject): InboxSettings = call("inbox_set_settings", buildJsonObject { put("p_settings", patch) })

    public suspend fun grantConsent(version: Int): InboxSettings =
        call("inbox_grant_consent", buildJsonObject { put("p_version", version) })

    public suspend fun revokeConsent(): InboxSettings = call("inbox_revoke_consent", JsonObject(emptyMap()))

    /** Whether learned rules may file by themselves (§15.8); null from a server that can't stop just those. */
    public suspend fun learnedFiling(): Boolean? = learned("inbox_learned_filing", JsonObject(emptyMap()))

    public suspend fun setLearnedFiling(on: Boolean): Boolean? =
        learned("inbox_set_learned_filing", buildJsonObject { put("p_on", on) })

    private suspend fun learned(
        name: String,
        body: JsonObject,
    ): Boolean? {
        val answer =
            try {
                transport.rpc(name, body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        val reply = runCatching { Json.parseToJsonElement(answer.body) as? JsonObject }.getOrNull()
        if (answer.status == 404 && (reply?.get("code") as? JsonPrimitive)?.contentOrNull == "PGRST202") return null
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return (reply?.get("learned_filing") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: throw InboxApiError.Malformed
    }
}

/** What Settings ▸ Smart Inbox shows and does (iOS `InboxSettingsModel`). */
public class InboxSettingsModel(
    private val api: InboxSettingsApi,
    /** The device switch (`InboxSmartFiling`) follows the server's `smart_filing`. */
    private val setDevice: suspend (Boolean) -> Unit = {},
) {
    public var settings: InboxSettings = InboxSettings()
        private set
    public var isLoaded: Boolean = false
        private set

    /** Whether learned rules may file; null until read, and where the server can't stop just those. */
    public var learnedFiling: Boolean? = null
        private set
    public var isSaving: Boolean = false
        private set

    /** A plain sentence for the last failure, or null. */
    public var message: String? = null
        private set

    /** Reads the server's settings; the device flag follows `smart_filing`. */
    public suspend fun load() {
        try {
            adopt(api.get())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = READ_FAILED
        }
    }

    /** [load], with the learned rules' own switch. Read first, so that a failure never shows the wrong switch. */
    public suspend fun loadWithLearned() {
        try {
            val learned = api.learnedFiling()
            adopt(api.get())
            learnedFiling = learned
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = READ_FAILED
        }
    }

    public suspend fun setLearnedFiling(on: Boolean): Unit = run { learnedFiling = api.setLearnedFiling(on) }

    /** The first switch-on: records consent to the current policy, then turns smart filing on. */
    public suspend fun agreeAndEnable() {
        val version = settings.consentCurrentVersion
        if (version == null) {
            message = UNAVAILABLE
            return
        }
        run {
            if (!settings.consentGiven) adopt(api.grantConsent(version))
            adopt(api.set(patch("smart_filing", true)))
        }
    }

    public suspend fun setSmartFiling(on: Boolean): Unit = run { adopt(api.set(patch("smart_filing", on))) }

    public suspend fun setDefaultLane(lane: String) {
        if (lane !in listOf("instant", "overnight")) return
        run { adopt(api.set(buildJsonObject { put("default_lane", lane) })) }
    }

    public suspend fun setAutoFile(on: Boolean): Unit = run { adopt(api.set(patch("auto_file", on))) }

    /** How long originals are kept (0, 30 or 90 days); anything else is ignored. */
    public suspend fun setRetention(days: Int) {
        if (days !in InboxSettings.RETENTION_CHOICES) return
        run { adopt(api.set(buildJsonObject { put("retention_days", days) })) }
    }

    /** Withdraws consent and stops smart filing here, so nothing more is sent. */
    public suspend fun withdrawConsent() {
        run {
            adopt(api.revokeConsent())
            if (settings.smartFiling) adopt(api.set(patch("smart_filing", false)))
        }
    }

    private fun patch(
        key: String,
        on: Boolean,
    ): JsonObject = buildJsonObject { put(key, on) }

    private suspend fun run(work: suspend () -> Unit) {
        isSaving = true
        message = null
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = SAVE_FAILED
        } finally {
            isSaving = false
        }
    }

    private suspend fun adopt(value: InboxSettings) {
        settings = value
        isLoaded = true
        message = null
        setDevice(value.smartFiling)
    }

    public companion object {
        public const val READ_FAILED: String = "ClearList couldn't read your Smart Inbox settings."
        public const val SAVE_FAILED: String = "ClearList couldn't save that. Check your connection and try again."
        public const val UNAVAILABLE: String = "Smart Inbox isn't available on your account yet."
    }
}

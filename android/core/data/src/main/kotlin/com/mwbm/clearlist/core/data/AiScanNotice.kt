package com.mwbm.clearlist.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The remembered Continue: accepted, when (epoch millis), and which notice wording. The one-time notice comes
 * before an AI scan of a receipt, bill or booking (iOS `AIScanNotice`, ServicesAIScanNotice.swift; GDPR sweep
 * DEV-01). It is remembered per account, so a second account on this phone sees it too. The wording is in the
 * receipts and trip modules' strings (OWNER REVIEW there and in the Swift).
 */
public data class AiScanConsent(
    val accepted: Boolean,
    /** Epoch milliseconds. Always a [Long], never an [Int]. */
    val timestampMillis: Long,
    val noticeVersion: Int,
) {
    public fun isCurrent(version: Int = AiScanNotice.NOTICE_VERSION): Boolean = accepted && noticeVersion == version
}

public interface AiScanNoticeStore {
    /** The stored record for [scope], or null when there is none, it is a legacy boolean, or it cannot be read. */
    public fun record(scope: String): AiScanConsent?

    /** Whether the account [scope] has continued past the current notice. */
    public fun isAccepted(scope: String): Boolean = record(scope)?.isCurrent() == true

    /** Remembers that the account [scope] has continued past the current notice. */
    public fun accept(scope: String)

    /** Forgets that the account [scope] continued, so the notice shows again (withdrawing the agreement). */
    public fun forget(scope: String)
}

public object AiScanNotice {
    /** Bumped when the notice wording changes, so an older Continue is asked again (iOS `noticeVersion`). */
    public const val NOTICE_VERSION: Int = 2

    /**
     * Whether to show the notice before this scan: the scan goes through our server (signed in, [accountScope] set)
     * and this account hasn't continued past the current notice. A signed-out scan with the person's own key goes
     * straight to Anthropic under their own account (iOS `needed(accountID:)`).
     */
    public fun needed(
        accountScope: String?,
        store: AiScanNoticeStore,
    ): Boolean = accountScope != null && !store.isAccepted(accountScope.lowercase())

    /** Records the answer "Continue" for [accountScope] (lower-cased, as iOS does). */
    public fun accept(
        accountScope: String,
        store: AiScanNoticeStore,
    ) {
        store.accept(accountScope.lowercase())
    }

    /** Whether [accountScope] has continued past the current notice and it is remembered (null, signed out: no). */
    public fun isRemembered(
        accountScope: String?,
        store: AiScanNoticeStore,
    ): Boolean = accountScope != null && store.isAccepted(accountScope.lowercase())

    /** Withdraws the answer "Continue" for [accountScope]: the notice shows again before the next AI scan. */
    public fun forget(
        accountScope: String,
        store: AiScanNoticeStore,
    ) {
        store.forget(accountScope.lowercase())
    }

    /**
     * Encodes a consent record as a JSON object string. Timestamp is written as a decimal integer (a [Long]).
     * Used by the Android preferences store; tests round-trip it.
     */
    public fun encode(consent: AiScanConsent): String =
        """{"accepted":${consent.accepted},"timestamp":${consent.timestampMillis},"noticeVersion":${consent.noticeVersion}}"""

    /**
     * Reads a record written by [encode]. Anything else, including a blank or truncated string, is null: the
     * caller re-prompts rather than crashing.
     */
    public fun decode(raw: String): AiScanConsent? =
        try {
            val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return null
            val acceptedPrim = obj["accepted"]?.jsonPrimitive ?: return null
            if (acceptedPrim.isString) return null
            val accepted = acceptedPrim.booleanOrNull ?: return null
            val timestampPrim = obj["timestamp"]?.jsonPrimitive ?: return null
            if (timestampPrim.isString || timestampPrim.content.any { it == '.' || it == 'e' || it == 'E' }) return null
            val timestamp = timestampPrim.longOrNull ?: return null
            val versionPrim = obj["noticeVersion"]?.jsonPrimitive ?: return null
            if (versionPrim.isString || versionPrim.content.any { it == '.' }) return null
            val version = versionPrim.intOrNull ?: return null
            AiScanConsent(accepted, timestamp, version)
        } catch (_: Exception) {
            null
        }
}

package com.mwbm.clearlist.core.network.inbox

/**
 * `keyID.secret`, the value of the `X-ClearList-Capture` header (iOS `InboxCaptureKey`, UtilitiesInboxKeychain.swift). The
 * secret is never logged: [toString] leaves it out.
 */
public class InboxCaptureKey(
    public val keyId: String,
    public val secret: String,
) {
    public val headerValue: String get() = "$keyId.$secret"

    override fun equals(other: Any?): Boolean = other is InboxCaptureKey && other.keyId == keyId && other.secret == secret

    override fun hashCode(): Int = 31 * keyId.hashCode() + secret.hashCode()

    override fun toString(): String = "InboxCaptureKey(keyId=$keyId)"

    public companion object {
        /** The key a header value names, split at its first dot (the secret may hold more); null when either side is empty. */
        public fun parse(headerValue: String): InboxCaptureKey? {
            val dot = headerValue.indexOf('.')
            if (dot < 0) return null
            val id = headerValue.substring(0, dot)
            val secret = headerValue.substring(dot + 1)
            return if (id.isEmpty() || secret.isEmpty()) null else InboxCaptureKey(id, secret)
        }
    }
}

/**
 * The per-device capture key of each account scope (iOS `InboxKeychain`). The app backs it with the Android Keystore; the
 * secret never leaves it. Calls block on storage, so call from a background thread.
 */
public interface InboxCaptureKeyStore {
    /** The key stored for [scope], or null when there is none or it can't be read now. */
    public fun load(scope: String): InboxCaptureKey?

    /** Stores [key] for [scope], replacing any earlier one. Throws `IOException` when it couldn't be written. */
    public fun save(
        key: InboxCaptureKey,
        scope: String,
    )

    /** Removes the key of [scope]; true when it is gone (including when there was none). */
    public fun delete(scope: String): Boolean
}

package com.mwbm.clearlist.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Opening an end-to-end sealed push alert (docs/gdpr/PUSH_E2E.md section 5; iOS `PushE2E`, UtilitiesPushE2E.swift). The
 * server sealed what the person sees with AES-256-GCM under a key only this device holds, so Google carried "ClearList"
 * and an envelope and nothing else. Nothing here is logged: not a key, not the text. The shared vectors,
 * `supabase/tests/push-e2e-vectors.json`, are checked by PushE2ETest.
 */
public object PushE2E {
    /** What an opened envelope shows and routes. */
    public class Opened(
        public val title: String,
        public val body: String,
        public val thread: String?,
        /** Today's routing keys (`listID`, `billID`, `settlementID`, `inbox`, `importID`), for the routers unchanged. */
        public val data: Map<String, String>,
    )

    public const val GENERIC_TITLE: String = "ClearList"
    public const val GENERIC_BODY: String = "New activity"

    /** The key id of [key]: the lowercase hex of the first 4 bytes of its SHA-256. */
    public fun kid(key: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(key)
            .take(4)
            .joinToString("") { "%02x".format(it) }

    /**
     * Section 5, steps 1 to 6, over an FCM data map (`v`, `kid`, `cat`, `id`, `n`, `c`, all strings). Null means "show the
     * generic alert": an unknown version or category, a field that is missing or won't decode, no key with that kid, a
     * tag that fails, or a plaintext that isn't the expected JSON. [keyFor] gives the key (32 bytes) for a kid.
     */
    public fun open(
        envelope: Map<String, String?>,
        keyFor: (String) -> ByteArray?,
    ): Opened? {
        if (envelope["v"] != "1") return null
        val cat = envelope["cat"]?.takeIf { it == "list" || it == "inbox" || it == "live" } ?: return null
        val kid = envelope["kid"] ?: return null
        val id = envelope["id"] ?: return null
        val nonce = decode(envelope["n"])?.takeIf { it.size == 12 } ?: return null
        val sealed = decode(envelope["c"])?.takeIf { it.size >= 16 } ?: return null
        val key = keyFor(kid)?.takeIf { it.size == 32 } ?: return null
        val plain =
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                cipher.updateAAD("clearlist-push:1:$cat:$id".toByteArray(Charsets.UTF_8))
                cipher.doFinal(sealed)
            } catch (_: java.security.GeneralSecurityException) {
                return null
            }
        var end = plain.size
        while (end > 0 && plain[end - 1] == SPACE) end--
        val text =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(plain, 0, end))
                    .toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return null
            }
        val root =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
        val title = string(root["title"]) ?: return null
        val body = string(root["body"]) ?: return null
        val data =
            (root["data"] as? JsonObject)
                ?.mapNotNull { (name, value) -> string(value)?.let { name to it } }
                ?.toMap()
                .orEmpty()
        return Opened(title, body, string(root["thread"]), data)
    }

    private const val SPACE: Byte = 0x20

    private fun string(element: kotlinx.serialization.json.JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun decode(text: String?): ByteArray? =
        try {
            text?.let { Base64.getDecoder().decode(it) }
        } catch (_: IllegalArgumentException) {
            null
        }
}

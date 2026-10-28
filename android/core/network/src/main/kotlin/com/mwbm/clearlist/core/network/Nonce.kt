package com.mwbm.clearlist.core.network

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The sign-in nonce (API_CONTRACT §1.1). The identity provider gets
 * [sha256] of the raw value and embeds it in its token; Supabase gets the raw
 * value and checks the two match, so a stolen token can't be replayed.
 */
public object Nonce {
    private val random = SecureRandom()

    /** 32 random bytes as 64 lowercase hex characters (iOS `SecRandomCopyBytes`). */
    public fun raw(): String = ByteArray(32).also(random::nextBytes).hex()

    /** Lowercase hex SHA-256 of the UTF-8 [raw] value. */
    public fun sha256(raw: String): String = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).hex()

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

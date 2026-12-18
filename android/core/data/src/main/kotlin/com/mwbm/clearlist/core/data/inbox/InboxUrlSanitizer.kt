package com.mwbm.clearlist.core.data.inbox

/**
 * Cleans a shared or Safari link before it is queued (iOS `InboxURLSanitizer`, ServicesInboxURLSanitizer.swift; GDPR sweep DEV-07).
 * A page address can carry a session or reset token, an e-mail address or a tracking id, none of which the Smart Inbox needs: it
 * fetches the page and reads what is on it. So the fragment goes, and so does any query parameter that is a known tracker or a
 * known secret by name. Every other parameter stays, byte for byte and in order, so product and booking links still resolve.
 * The shared vectors are `supabase/tests/url-sanitize-vectors.json`.
 */
public object InboxUrlSanitizer {
    private val TRACKING_NAMES =
        setOf("fbclid", "gclid", "dclid", "msclkid", "mc_eid", "mc_cid", "_hsenc", "_hsmi", "igshid", "yclid", "ref_src")
    private val SECRET_NAMES =
        setOf("email", "e", "token", "access_token", "auth", "session", "sid", "key", "code", "password", "reset")

    /** [link] without its fragment and its tracking or secret parameters; anything that isn't an http(s) link comes back as it was. */
    public fun clean(link: String): String {
        val lower = link.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return link
        val withoutFragment = link.substringBefore('#')
        val mark = withoutFragment.indexOf('?')
        if (mark < 0) return withoutFragment
        val base = withoutFragment.substring(0, mark)
        val kept =
            withoutFragment
                .substring(mark + 1)
                .split('&')
                .filter { it.isNotEmpty() && !isDropped(it.substringBefore('=')) }
        return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
    }

    private fun isDropped(rawName: String): Boolean {
        val name = decodeAscii(rawName).lowercase()
        return name.startsWith("utm_") || name in TRACKING_NAMES || name in SECRET_NAMES
    }

    /** Decodes `%XX` for ASCII only (the names we match are ASCII); anything else stays, so no charset differs between JVM and ART. */
    private fun decodeAscii(text: String): String {
        if ('%' !in text) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val value = if (c == '%' && i + 2 < text.length) hex(text[i + 1], text[i + 2]) else -1
            if (value in 0..0x7F) {
                out.append(value.toChar())
                i += 3
            } else {
                out.append(c)
                i += 1
            }
        }
        return out.toString()
    }

    private fun hex(
        high: Char,
        low: Char,
    ): Int {
        val h = Character.digit(high, 16)
        val l = Character.digit(low, 16)
        return if (h < 0 || l < 0) -1 else h * 16 + l
    }
}

package com.mwbm.clearlist.core.common

/**
 * The https links an item can carry (holiday plan M1), port of iOS `LinkURL` (`UtilitiesLinkURL.swift:14-180`). One
 * spec on three platforms (iOS `LinkURL`, this, the server's `normalizeLink`), all string based and checked code point
 * by code point, with no `java.net.URI`, OkHttp `HttpUrl` or regex in the decision, so the JDK, ART and iOS give one
 * answer (docs/plans/designs/M1-links.md §2).
 *
 * Here rather than in `:core:features-logic` (the design's place) because `:core:network`'s preview reply and image
 * fetcher check links with it, and [ServerBounds.link] checks set S with it, as iOS's `ServerBounds.link` does.
 */
public object LinkUrl {
    /** The longest link, in Unicode scalars ([ServerBounds.LINK_LENGTH]). */
    public const val MAX_LENGTH: Int = ServerBounds.LINK_LENGTH

    private const val PREFIX = "https://"

    /**
     * Set S: Unicode White_Space, the C0 and C1 controls, and the zero-width characters. Refused anywhere in a link and
     * trimmed from the ends of input (`UtilitiesLinkURL.swift:19-23`). A lone UTF-16 surrogate, which a Swift string
     * can't hold and Postgres can't store, is refused too.
     */
    public fun isRefused(codePoint: Int): Boolean = isWhitespaceOrControl(codePoint) || isZeroWidth(codePoint) || isSurrogate(codePoint)

    /**
     * Unicode White_Space and the C0/C1 controls: set S without the zero-width characters, which join emoji in titles
     * (`UtilitiesLinkURL.swift:25-35`).
     */
    public fun isWhitespaceOrControl(codePoint: Int): Boolean =
        when (codePoint) {
            in 0x0000..0x0020, in 0x007F..0x00A0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
            else -> false
        }

    /** `UtilitiesLinkURL.swift:37-42`. */
    private fun isZeroWidth(codePoint: Int): Boolean =
        when (codePoint) {
            0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF -> true
            else -> false
        }

    private fun isSurrogate(codePoint: Int): Boolean = codePoint in 0xD800..0xDFFF

    /** [text] with set S trimmed from both ends (`UtilitiesLinkURL.swift:44-50`). */
    public fun trimmed(text: String): String {
        val scalars = text.codePoints().toArray()
        var start = 0
        var end = scalars.size
        while (start < end && isRefused(scalars[start])) start++
        while (end > start && isRefused(scalars[end - 1])) end--
        return string(scalars, start, end)
    }

    /**
     * The canonical `https://host/rest` for [raw], or null when it isn't one public https page
     * (`UtilitiesLinkURL.swift:52-110`). [allowSchemeless] (the Item Details field only) adds `https://` to input
     * without a scheme.
     */
    public fun normalized(
        raw: String,
        allowSchemeless: Boolean = false,
    ): String? {
        // 1. Trim S from both ends; S or a backslash anywhere else refuses.
        var scalars = trimmed(raw).codePoints().toArray()
        if (scalars.any { isRefused(it) || it == '\\'.code }) return null

        // 2. A scheme (`^[A-Za-z][A-Za-z0-9+.-]*:`), else https:// when allowed.
        if (schemeLength(scalars) == null) {
            if (!allowSchemeless) return null
            scalars = PREFIX.codePoints().toArray() + scalars
        }

        // 3. `scheme://authority rest`, with the scheme https.
        val colon = schemeLength(scalars) ?: return null
        if (asciiLowercased(string(scalars, 0, colon)) != "https") return null
        if (scalars.size < colon + 3 || scalars[colon] != ':'.code || scalars[colon + 1] != '/'.code || scalars[colon + 2] != '/'.code) {
            return null
        }
        val afterSlashes = colon + 3
        var authorityEnd = afterSlashes
        while (authorityEnd < scalars.size && scalars[authorityEnd] !in AUTHORITY_ENDS) authorityEnd++
        val authority = scalars.copyOfRange(afterSlashes, authorityEnd)
        var rest = string(scalars, authorityEnd, scalars.size)

        // 4. No user info, no IP-literal brackets.
        if ('@'.code in authority || authority.firstOrNull() == '['.code) return null

        // 5. The port, after the last colon: none, or 443 (dropped).
        var hostScalars = authority
        val portColon = authority.lastIndexOf(':'.code)
        if (portColon >= 0) {
            val port = authority.copyOfRange(portColon + 1, authority.size)
            if (!port.all(::isAsciiDigit)) return null
            if (port.isNotEmpty() && string(port.dropWhile { it == '0'.code }.toIntArray()) != "443") return null
            hostScalars = authority.copyOfRange(0, portColon)
        }

        // 6. An ASCII DNS name of 2+ labels whose last label has a letter (no IPv4 form). Checked as ASCII before
        //    lowercasing, so no Unicode case folding (U+212A KELVIN SIGN to "k") lets a non-ASCII host through.
        if (!hostScalars.all { it < 0x80 }) return null
        var host = asciiLowercased(string(hostScalars))
        if (host.endsWith('.')) host = host.dropLast(1)
        if (!isValidHost(host)) return null

        // 7. No local or special-use names.
        if (host == "localhost" || REFUSED_SUFFIXES.any { host.endsWith(it) }) return null

        // 8–9. The rest code point for code point, starting with "/"; at most 2048 scalars.
        if (!rest.startsWith('/')) rest = "/$rest"
        val result = PREFIX + host + rest
        return result.takeIf { it.codePointCount(0, it.length) <= MAX_LENGTH }
    }

    /**
     * Text pasted or typed into a list's add bar is a link only when the whole input, trimmed, is one https URL (no
     * scheme-less forms) (`UtilitiesLinkURL.swift:112-116`).
     */
    public fun pastedLink(text: String): String? = normalized(text, allowSchemeless = false)

    /**
     * The link's host for display, minus a leading "www." when what remains still has a dot ("www.com" stays). Null
     * when [link] isn't a valid link (`UtilitiesLinkURL.swift:118-129`).
     */
    public fun displayHost(link: String): String? {
        val normalized = normalized(link, allowSchemeless = false) ?: return null
        val host = normalized.removePrefix(PREFIX).substringBefore('/')
        if (host.startsWith("www.")) {
            val rest = host.removePrefix("www.")
            if ('.' in rest) return rest
        }
        return host
    }

    /** What committing Item Details' link field does (iOS `LinkURL.Edit`, `UtilitiesLinkURL.swift:131-139`). */
    public sealed interface Edit {
        /** Empty after trimming: remove the link. */
        public data object Clear : Edit

        /** A valid link, normalised. */
        public data class Set(
            val link: String,
        ) : Edit

        /** Neither: show the error and keep the old link. */
        public data object Invalid : Edit
    }

    /** `UtilitiesLinkURL.swift:141-145`. */
    public fun edit(draft: String): Edit {
        if (trimmed(draft).isEmpty()) return Edit.Clear
        val link = normalized(draft, allowSchemeless = true) ?: return Edit.Invalid
        return Edit.Set(link)
    }

    private val AUTHORITY_ENDS = intArrayOf('/'.code, '?'.code, '#'.code)

    private val REFUSED_SUFFIXES = listOf(".localhost", ".local", ".internal", ".arpa", ".invalid")

    /** The length of a leading `[A-Za-z][A-Za-z0-9+.-]*` followed by ":", or null (`UtilitiesLinkURL.swift:147-160`). */
    private fun schemeLength(scalars: IntArray): Int? {
        if (scalars.isEmpty() || !isAsciiLetter(scalars[0])) return null
        for (index in 1 until scalars.size) {
            val scalar = scalars[index]
            if (scalar == ':'.code) return index
            if (!isAsciiLetter(scalar) && !isAsciiDigit(scalar) && scalar != '+'.code && scalar != '.'.code && scalar != '-'.code) {
                return null
            }
        }
        return null
    }

    /**
     * At most 253 characters and 2+ labels; each label 1–63 of `[a-z0-9-]`, not starting or ending with "-"; the last
     * label has a letter and isn't a number (all digits, or `0x` and hex digits) (`UtilitiesLinkURL.swift:166-179`).
     */
    private fun isValidHost(host: String): Boolean {
        if (host.length > 253) return false
        val labels = host.split('.')
        if (labels.size < 2) return false
        for (label in labels) {
            if (label.length !in 1..63 || label.first() == '-' || label.last() == '-') return false
            if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return false
        }
        // The last label must not read as a number to a browser (WHATWG "ends in a number"): all digits (`127.1`,
        // `2130706433`) or `0x` and hex digits (`127.0.0.0x1`) would be an IPv4 address; and it has a letter.
        val last = labels.last()
        if (last.all { it in '0'..'9' }) return false
        if (last.startsWith("0x") && last.drop(2).all { it in '0'..'9' || it in 'a'..'f' }) return false
        return last.any { it in 'a'..'z' }
    }

    private fun isAsciiLetter(scalar: Int): Boolean = scalar in 'a'.code..'z'.code || scalar in 'A'.code..'Z'.code

    private fun isAsciiDigit(scalar: Int): Boolean = scalar in '0'.code..'9'.code

    /** A-Z to a-z and nothing else: no locale and no Unicode case mapping. */
    private fun asciiLowercased(text: String): String =
        buildString(text.length) {
            for (char in text) {
                append(
                    if (char in
                        'A'..'Z'
                    ) {
                        char + 32
                    } else {
                        char
                    },
                )
            }
        }

    private fun string(
        scalars: IntArray,
        start: Int = 0,
        end: Int = scalars.size,
    ): String = String(scalars, start, end - start)
}

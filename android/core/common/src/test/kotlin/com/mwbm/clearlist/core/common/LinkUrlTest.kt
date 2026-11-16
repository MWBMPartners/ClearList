package com.mwbm.clearlist.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The shared link rules (docs/plans/designs/M1-links.md §2: one table on iOS, Android and the server), ports of iOS
 * `ItemLinkTests` (ItemLinkTests.swift:41-129). All string based, so the JDK and ART give the same answers
 * (`:compat:device` runs these on ART).
 */
class LinkUrlTest {
    /** A link of exactly [scalars] Unicode scalars (ItemLinkTests.swift:16-20). */
    private fun link(ofLength: Int): String {
        val base = "https://example.com/"
        return base + "a".repeat(ofLength - base.length)
    }

    /** A link of exactly [ofLength] code points whose path holds 3 emoji (astral: two UTF-16 chars, four UTF-8 bytes, one code point each). */
    private fun astralLink(ofLength: Int): String {
        val base = "https://example.com/"
        return base + "\uD83D\uDE00".repeat(3) + "a".repeat(ofLength - base.length - 3)
    }

    /** iOS `ItemLinkTests.linkRulesMatchTheSharedTable`. */
    @Test
    fun `link rules match the shared table`() {
        // (input, output); null output means refused. Rows with a scheme answer the same either way, so they run with both.
        val same: List<Pair<String, String?>> =
            listOf(
                "https://www.johnlewis.com/le-creuset/p123" to "https://www.johnlewis.com/le-creuset/p123",
                "  https://Example.COM/Path?q=1#frag \n" to "https://example.com/Path?q=1#frag",
                "HTTPS://example.com" to "https://example.com/",
                "https://example.com:443/a" to "https://example.com/a",
                "https://example.com.:443" to "https://example.com/",
                "https://example.com?x=1" to "https://example.com/?x=1",
                "https://example.com/café" to "https://example.com/café",
                "https://xn--bcher-kva.de/" to "https://xn--bcher-kva.de/",
                "https://shop.example.co.uk/" to "https://shop.example.co.uk/",
                "http://example.com/" to null,
                "ftp://example.com" to null,
                "javascript:alert(1)" to null,
                "localhost:3000" to null,
                "https://example.com:8443/" to null,
                "https://user:pw@example.com/" to null,
                "https://localhost/" to null,
                "https://printer.local/" to null,
                "https://db.internal/" to null,
                "https://1.0.0.127.in-addr.arpa/" to null,
                "https://127.0.0.1/" to null,
                "https://2130706433/" to null,
                "https://0x7f.1/" to null,
                "https://127.0.0.0x1/" to null,
                "https://1.0x7f/" to null,
                "https://127.0.0.0X1/" to null,
                "https://1.0x/" to null,
                "https://example.0xAbC/" to null,
                "https://10.0.0.1./" to null,
                "https://example.0xg/" to "https://example.0xg/",
                "https://example.0x1.com/" to "https://example.0x1.com/",
                "https://[::1]/" to null,
                "https://exa mple.com/" to null,
                "https://example.com/a b" to null,
                "https://example.com/​x" to null,
                "https://bücher.de/" to null,
                "https://a_b.example.com/" to null,
                "https://-bad-.com/" to null,
                "https://example/" to null,
                "https://example.com\\@evil.com/" to null,
                "https://example.com\\\\@evil.com/" to null,
                "https:/example.com" to null,
                "https://" to null,
                astralLink(ofLength = 2048) to astralLink(ofLength = 2048),
                astralLink(ofLength = 2049) to null,
                link(ofLength = 2048) to link(ofLength = 2048),
                link(ofLength = 2049) to null,
            )
        for ((input, output) in same) {
            for (allowSchemeless in listOf(false, true)) {
                assertEquals(output, LinkUrl.normalized(input, allowSchemeless), "\"$input\" allowSchemeless: $allowSchemeless")
            }
        }
        // Without a scheme: only the Item Details field adds https://.
        assertEquals("https://example.com/item", LinkUrl.normalized("example.com/item", allowSchemeless = true))
        assertNull(LinkUrl.normalized("example.com/item", allowSchemeless = false))
        assertNull(LinkUrl.normalized("www.example.com", allowSchemeless = false))
        // Every answer is already normal.
        for ((_, output) in same) {
            if (output == null) continue
            assertEquals(output, LinkUrl.normalized(output))
            assertEquals(output, ServerBounds.link(output))
        }
        // The host is checked as ASCII before it's lowercased: U+212A KELVIN SIGN lowercases to "k" in Unicode.
        assertNull(LinkUrl.normalized("https://Kettle.example.com/"))
        assertNull(LinkUrl.normalized("https://example.Kom/"))
        // A lone surrogate (which a Swift string can't hold) is refused rather than sent.
        assertNull(LinkUrl.normalized("https://example.com/a\uD800b"))
        assertNull(ServerBounds.link("https://example.com/a\uD800b"))
    }

    /** iOS `ItemLinkTests.displayHostDropsOnlyALeadingWww`. */
    @Test
    fun `display host drops only a leading www`() {
        assertEquals("johnlewis.com", LinkUrl.displayHost("https://www.johnlewis.com/x"))
        assertEquals("www.com", LinkUrl.displayHost("https://www.com/"))
        assertEquals("m.example.com", LinkUrl.displayHost("https://m.example.com/"))
        assertEquals("example.com", LinkUrl.displayHost("https://WWW.Example.com:443/a?b"))
        assertEquals("shop.www.example.com", LinkUrl.displayHost("https://shop.www.example.com/"))
        assertNull(LinkUrl.displayHost("not a link"))
    }

    /** iOS `ItemLinkTests.editingALinkClearsSetsOrRefuses`. */
    @Test
    fun `editing a link clears, sets or refuses`() {
        assertEquals(LinkUrl.Edit.Clear, LinkUrl.edit(""))
        assertEquals(LinkUrl.Edit.Clear, LinkUrl.edit("  \n​"))
        assertEquals(LinkUrl.Edit.Set("https://example.com/kettle"), LinkUrl.edit("example.com/kettle"))
        assertEquals(LinkUrl.Edit.Set("https://example.com/"), LinkUrl.edit(" HTTPS://Example.com "))
        assertEquals(LinkUrl.Edit.Invalid, LinkUrl.edit("http://example.com/"))
        assertEquals(LinkUrl.Edit.Invalid, LinkUrl.edit("kettle"))
        assertEquals(LinkUrl.Edit.Invalid, LinkUrl.edit("https://localhost/"))
    }
}

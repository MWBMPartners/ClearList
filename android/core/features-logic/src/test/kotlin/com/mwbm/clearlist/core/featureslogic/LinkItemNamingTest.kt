package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Names for items added from a link: ports of iOS `ItemLinkTests` (ItemLinkTests.swift:543-571). */
class LinkItemNamingTest {
    private val kettle = "https://example.com/kettle"

    /** iOS `ItemLinkTests.itemNamesComeFromTheTitleElseTheHost`. */
    @Test
    fun `item names come from the title else the host`() {
        assertEquals(
            "Le Creuset Signature Casserole, 24cm",
            LinkItemNaming.name("Le Creuset Signature Casserole, 24cm", "johnlewis.com"),
        )
        assertEquals("Le Creuset Casserole 24cm", LinkItemNaming.name("  Le Creuset\n\tCasserole   24cm ", "johnlewis.com"))
        assertEquals("example.com", LinkItemNaming.name(null, "example.com"))
        assertEquals("example.com", LinkItemNaming.name(" \n ", "example.com"))
        val long = LinkItemNaming.name("é".repeat(1200), "example.com")
        assertEquals(ServerBounds.NAME_LENGTH, long.codePointCount(0, long.length))
        // Emoji joined with zero-width joiners stay whole.
        assertEquals("Family 👨‍👩‍👧 set", LinkItemNaming.name("Family 👨‍👩‍👧 set", "example.com"))
        // A cut just after a space leaves no space at the end.
        assertEquals("a".repeat(999), LinkItemNaming.name("a".repeat(999) + " bcd", "example.com"))
    }

    /** iOS `ItemLinkTests.aLateTitleRenamesOnlyAnUntouchedHostName`. */
    @Test
    fun `a late title renames only an untouched host name`() {
        val host = "example.com"
        assertEquals("Kettle 1.7L", LinkItemNaming.lateName(host, host, kettle, kettle, "Kettle 1.7L"))
        // Renamed by the user, or the link changed or removed: never overwritten.
        assertNull(LinkItemNaming.lateName("Our kettle", host, kettle, kettle, "Kettle"))
        assertNull(LinkItemNaming.lateName(host, host, "https://example.com/other", kettle, "Kettle"))
        assertNull(LinkItemNaming.lateName(host, host, null, kettle, "Kettle"))
        // No title, or one that gives the same name: nothing to do.
        assertNull(LinkItemNaming.lateName(host, host, kettle, kettle, null))
        assertNull(LinkItemNaming.lateName(host, host, kettle, kettle, "  "))
        assertNull(LinkItemNaming.lateName(host, host, kettle, kettle, host))
    }

    /** iOS `LinkPreviewTests.theRenameToastSaysWhereTheNameCameFromAndStaysSixSecondsLongerWithVoiceOver`. */
    @Test
    fun `the rename toast says where the name came from and stays longer with a screen reader`() {
        assertEquals("Named from the link", LinkItemNaming.TOAST_TEXT)
        assertEquals(6.0, LinkItemNaming.toastSeconds(voiceOver = false))
        assertEquals(15.0, LinkItemNaming.toastSeconds(voiceOver = true))
        assertTrue(LinkItemNaming.toastSeconds(voiceOver = true) > 6.0)
    }
}

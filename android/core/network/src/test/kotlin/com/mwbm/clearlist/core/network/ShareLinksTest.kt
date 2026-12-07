package com.mwbm.clearlist.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS ShareLinkTests (links and join-token parsing). */
class ShareLinksTest {
    @Test
    fun `list invite uses the ClearList site`() {
        assertEquals("https://clearl1st.mwbm.io/join?token=abc123", ShareLinks.listInvite("abc123"))
    }

    @Test
    fun `app share uses the get page`() {
        assertEquals("https://clearl1st.mwbm.io/get", ShareLinks.APP)
    }

    @Test
    fun `join token accepts the site and the custom scheme`() {
        assertEquals("abc123", ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=abc123"))
        assertEquals("abc123", ShareLinks.joinToken("clearlist://joinList?token=abc123"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/lists"))
    }

    @Test
    fun `join links are matched loosely by case and path, strictly by host`() {
        assertEquals("abc", ShareLinks.joinToken("CLEARLIST://JOINLIST?token=abc"))
        assertEquals("abc", ShareLinks.joinToken("https://Clearl1st.mwbm.io/join/extra?x=1&token=abc"))
        assertNull(ShareLinks.joinToken("http://Clearl1st.mwbm.io/join/extra?x=1&token=abc"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=a+b%20c"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=a%20b"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=%3Cscript%3E"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=a%2Bb"))
        assertNull(ShareLinks.joinToken("clearlist://joinList?token=x%26next%3D"))
        assertEquals("abc_DEF-123", ShareLinks.joinToken("clearlist://joinList?token=abc_DEF-123"))
        assertEquals("a".repeat(200), ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=${"a".repeat(200)}"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token=${"a".repeat(201)}"))
        assertNull(ShareLinks.joinToken("https://clearlist.mwbm.io/join?token=abc"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/joiner?token=abc"))
        assertNull(ShareLinks.joinToken("https://clearl1st.mwbm.io/join?token="))
        assertNull(ShareLinks.joinToken("ftp://clearl1st.mwbm.io/join?token=abc"))
        assertNull(ShareLinks.joinToken("not a url"))
    }

    @Test
    fun `invite tokens are 128 random bits in lowercase hex`() {
        val token = SupabaseRest.newInviteToken()
        assertTrue(Regex("^[0-9a-f]{32}$").matches(token))
        assertNotEquals(token, SupabaseRest.newInviteToken())
    }
}

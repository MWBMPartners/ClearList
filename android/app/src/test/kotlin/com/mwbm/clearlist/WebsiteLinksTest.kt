package com.mwbm.clearlist

import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.network.ShareLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

/**
 * Every page of the website the app opens is one the website has (this repository's web/, its React routes), so a
 * link in Settings or the Delete Account sheet never lands on the home page the website sends unknown paths to.
 */
class WebsiteLinksTest {
    private val web =
        File(
            System.getProperty("clearlist.web")
                ?: throw AssertionError("clearlist.web isn't set (app/build.gradle.kts sets it)"),
        )

    /** The paths `<Route path="…">` declares (web/src/App.tsx), less the catch-all. */
    private val routes: Set<String> by lazy {
        Regex("""<Route path="([^"]+)"""")
            .findAll(File(web, "src/App.tsx").readText())
            .map { it.groupValues[1] }
            .filterNot { it == "*" }
            .toSet()
    }

    @Test
    fun `the website's pages the app links to exist`() {
        val links =
            mapOf(
                "About ▸ Get ClearList and Share ClearList" to ShareLinks.APP,
                "About ▸ Privacy Policy" to ShareLinks.PRIVACY,
                "Delete Account ▸ Open Support Page" to AppleAccountDeletion.SUPPORT_URL,
                "an invite" to ShareLinks.listInvite("0123456789abcdef"),
            )
        for ((where, link) in links) {
            val uri = URI(link)
            assertEquals(where, "clearl1st.mwbm.io", uri.host)
            assertTrue("$where opens ${uri.path}, which web/src/App.tsx doesn't route (it has $routes)", uri.path in routes)
        }
    }

    @Test
    fun `the privacy page is the one the policy text lives on`() {
        val app = File(web, "src/App.tsx").readText()
        assertTrue(Regex("""<Route path="/privacy" element=\{<PrivacyPage />}""").containsMatchIn(app))
        assertTrue("export function PrivacyPage" in File(web, "src/pages/Legal.tsx").readText())
    }
}

package com.mwbm.clearlist

import com.mwbm.clearlist.core.network.ShareLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

/**
 * Every page of the website the app opens is one the website has (this repository's web/: a React route, or a path
 * public/_redirects serves as one of its static pages), so a link in Settings or the Delete Account sheet never lands
 * on the home page the website sends unknown paths to.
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

    /** Paths public/_redirects answers with a static page that exists (`/join /invite.html 200`), less the catch-all. */
    private val staticPages: Set<String> by lazy {
        File(web, "public/_redirects")
            .readLines()
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 3 && it[2] == "200" && it[0] != "/*" && File(web, "public${it[1]}").isFile }
            .map { it[0] }
            .toSet()
    }

    @Test
    fun `the website's pages the app links to exist`() {
        val links =
            mapOf(
                "About ▸ Get ClearList and Share ClearList" to ShareLinks.APP,
                "About ▸ Privacy Policy" to ShareLinks.PRIVACY,
                "an invite" to ShareLinks.listInvite("0123456789abcdef"),
            )
        for ((where, link) in links) {
            val uri = URI(link)
            assertEquals(where, "clearl1st.mwbm.io", uri.host)
            assertTrue(
                "$where opens ${uri.path}, which the website neither routes (web/src/App.tsx: $routes) " +
                    "nor serves as a static page (web/public/_redirects: $staticPages)",
                uri.path in routes || uri.path in staticPages,
            )
        }
    }

    @Test
    fun `the privacy page is the one the policy text lives on`() {
        val app = File(web, "src/App.tsx").readText()
        assertTrue(Regex("""<Route path="/privacy" element=\{<PrivacyPage />}""").containsMatchIn(app))
        assertTrue("export function PrivacyPage" in File(web, "src/pages/Legal.tsx").readText())
    }
}

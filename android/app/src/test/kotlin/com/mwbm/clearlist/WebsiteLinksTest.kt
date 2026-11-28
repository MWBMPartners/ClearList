package com.mwbm.clearlist

import com.mwbm.clearlist.core.network.ShareLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

/**
 * Every page of the website the app opens is one the website has (this repository's web/: a React route, or a path
 * public/.htaccess serves), so a link in Settings never lands on a path Apache would 404.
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

    /** Paths public/.htaccess rewrites, including /delete-account. There is no catch-all to index.html. */
    private val servedPaths: Set<String> by lazy {
        val htaccess = File(web, "public/.htaccess").readText()
        val paths = mutableSetOf<String>()
        for (match in Regex("""RewriteRule \^(join|get)/\?\$""").findAll(htaccess)) {
            val name = match.groupValues[1]
            paths += "/$name"
            paths += "/$name/"
        }
        if (Regex("""RewriteRule \^\(privacy\|support\|delete-account\)/\?\$""").containsMatchIn(htaccess)) {
            for (name in listOf("privacy", "support", "delete-account")) {
                paths += "/$name"
                paths += "/$name/"
            }
        }
        check("/delete-account" in paths) { "Apache does not serve /delete-account" }
        paths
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
                    "nor serves (web/public/.htaccess: $servedPaths)",
                uri.path in routes || uri.path in servedPaths,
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

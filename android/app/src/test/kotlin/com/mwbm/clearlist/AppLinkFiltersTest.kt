package com.mwbm.clearlist

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Which links open the app, read from its manifest by the platform's own parser: the `clearlist` scheme (iOS
 * CFBundleURLSchemes) and, as App Links Android verifies against `/.well-known/assetlinks.json`
 * (docs/APP_LINKS.md), the website paths iOS claims in `apple-app-site-association`: /join, /join/… and /get.
 */
@Config(application = android.app.Application::class)
@RunWith(AndroidJUnit4::class)
class AppLinkFiltersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val main = ComponentName(context, MainActivity::class.java)

    /** The activities a browser's tap on [link] could open (a VIEW intent marked BROWSABLE, as browsers send). */
    private fun opens(link: String): Boolean =
        context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE), 0)
            .any { it.activityInfo.name == MainActivity::class.java.name }

    @Test
    fun `invites and the app's own links open the app, and nothing else on the website does`() {
        for (link in listOf(
            "https://clearl1st.mwbm.io/join?token=abc123",
            "https://clearl1st.mwbm.io/join/?token=abc123",
            "https://clearl1st.mwbm.io/join/extra?token=abc123",
            "https://clearl1st.mwbm.io/get",
            "clearlist://joinList?token=abc123",
            "clearlist://list?id=0C3D5E2A-6F1B-4C11-9A7E-2B4D6F8A0C1E",
            "clearlist://addItems?listId=L1&items=Milk",
            "clearlist://recipe?code=XYZ",
            "clearlist://shortcut/StartShopping",
        )) {
            assertTrue(link, opens(link))
        }
        for (link in listOf(
            "https://clearl1st.mwbm.io/",
            "https://clearl1st.mwbm.io/privacy",
            "https://clearl1st.mwbm.io/joiner?token=abc123",
            "https://clearl1st.mwbm.io/get/more",
            "https://example.com/join?token=abc123",
            // App Links are https only; iOS's universal links are too.
            "http://clearl1st.mwbm.io/join?token=abc123",
            "clearlist://settings",
            "clearlist://shortcut",
        )) {
            assertTrue(link, !opens(link))
        }
    }

    /**
     * `android.net.Uri.getHost` returns the host as the link spells it. It does not lowercase it.
     * [IntentFilter.match] on the manifest's own filters, and [android.content.pm.PackageManager.queryIntentActivities],
     * still deliver `addItems`, `joinList`, `ADDITEMS` and `additems`. `clearlist://settings` is not delivered.
     */
    @Test
    fun `Uri keeps the host spelling and the filter matches a clearlist host in any case`() {
        assertEquals("addItems", Uri.parse("clearlist://addItems?listId=1").host)
        assertEquals("joinList", Uri.parse("clearlist://joinList?token=abc").host)
        assertEquals("ADDITEMS", Uri.parse("clearlist://ADDITEMS?listId=1").host)
        assertEquals("additems", Uri.parse("clearlist://additems?listId=1").host)
        val filters =
            shadowOf(context.packageManager)
                .getIntentFiltersForActivity(main)
                .filter { it.hasDataScheme("clearlist") }
        val list = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val delivered =
            mapOf(
                "clearlist://addItems?listId=$list&items=Milk" to true,
                "clearlist://joinList?token=abc" to true,
                "clearlist://ADDITEMS?listId=$list&items=Milk" to true,
                "clearlist://additems?listId=$list&items=Milk" to true,
                "clearlist://shortcut/StartShopping" to true,
                "clearlist://settings" to false,
            )
        for ((link, expected) in delivered) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
            val matched = filters.any { it.match(context.contentResolver, intent, true, "AppLinkFiltersTest") >= 0 }
            assertEquals(link, expected, matched)
            assertEquals(link, expected, opens(link))
        }
    }

    @Test
    fun `the website's links ask Android to verify them, and the app's own scheme doesn't`() {
        val filters = shadowOf(context.packageManager).getIntentFiltersForActivity(main)
        val web = filters.filter { it.hasDataScheme("https") }
        assertEquals(1, web.size)
        val appLinks = web.single()
        assertEquals(listOf("clearl1st.mwbm.io"), (0 until appLinks.countDataAuthorities()).map { appLinks.getDataAuthority(it).host })
        assertTrue("autoVerify on the https filter", appLinks.autoVerifies())
        val schemes = filters.filter { it.hasDataScheme("clearlist") }
        assertEquals(2, schemes.size)
        assertTrue("no autoVerify on the custom scheme", schemes.none { it.autoVerifies() })
    }

    /** `IntentFilter.getAutoVerify()` is hidden from apps; Robolectric's framework classes have it. */
    private fun IntentFilter.autoVerifies(): Boolean = IntentFilter::class.java.getMethod("getAutoVerify").invoke(this) as Boolean
}

package com.mwbm.clearlist.core.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/**
 * HTTPS links handed out from the app (iOS `ShareLinks`). The host opens
 * ClearList when it is installed (App Links on Android), and the same page
 * lets someone join in the browser.
 */
public object ShareLinks {
    public const val ORIGIN: String = "https://clearl1st.mwbm.io"

    /** Share the app itself. */
    public const val APP: String = "$ORIGIN/get"

    /**
     * The privacy policy (web/src/pages/Legal.tsx `PrivacyPage`), Settings ▸ About ▸ Privacy Policy on Android: Play's
     * User Data policy wants it linked in the app as well as on the store listing. iOS has no such row yet.
     */
    public const val PRIVACY: String = "$ORIGIN/privacy"

    /** Share one list so the other person can join it. */
    public fun listInvite(token: String): String =
        "$ORIGIN/join"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("token", token)
            .build()
            .toString()

    /** The invite token from `clearlist://joinList?token=…` or `https://clearl1st.mwbm.io/join[/…]?token=…`, else null (iOS `joinToken(from:)`). */
    public fun joinToken(link: String): String? {
        val uri =
            try {
                URI(link)
            } catch (_: URISyntaxException) {
                return null
            }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase() ?: uri.authority?.lowercase()
        val token =
            uri.rawQuery
                ?.split('&')
                ?.map { it.substringBefore('=') to it.substringAfter('=', "") }
                ?.firstOrNull { it.first == "token" }
                ?.second
                // The charset by name: Android has `decode(String, Charset)` only from API 33.
                ?.let { URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8.name()) }
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        if (scheme == "clearlist" && host == "joinlist") return token
        val path = uri.path.orEmpty().lowercase()
        if ((scheme == "https" || scheme == "http") && host == "clearl1st.mwbm.io" && (path == "/join" || path.startsWith("/join/"))) {
            return token
        }
        return null
    }
}

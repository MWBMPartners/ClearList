package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.SwiftText
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.time.DateTimeException
import java.time.LocalDate

/**
 * A link that opens the app (iOS `ContentView.handleDeepLink`, ContentView.swift:528-545; inventory §1.3): an
 * invite, or one of the `clearlist://` routes that widgets, shortcuts and the recipe site open. Values are kept as
 * the link spells them; whoever acts on one checks it (a list id that names no list does nothing, as on iOS).
 */
public sealed interface DeepLink {
    /** `clearlist://joinList?token=…` or `https://clearl1st.mwbm.io/join[/…]?token=…` ([ShareLinks.joinToken]). */
    public data class Join(
        val token: String,
    ) : DeepLink

    /**
     * `clearlist://list?id=…`: a widget tap opens that list (ContentView.swift:607-615). A bill alert's tap adds
     * `&bill=<id>` (holiday plan M7 §4.3): [billId] is that id, lowercase, when it's one (iOS keeps a valid UUID only,
     * ClearlistApp.swift `AlertRoute`). A trip day's tap (a Now and next widget or a "Leave in 10 min" reminder, holiday plan M9a §2.8) adds
     * `&stop=<stop>&day=<yyyy-MM-dd>`: [tripDay] is `<stop lowercase>|<day>` when the stop is a UUID and the day a real date (iOS
     * `TripDayLink.parse`, UtilitiesNowNext.swift), else null, and the link just opens the list.
     */
    public data class OpenList(
        val listId: String,
        val billId: String? = null,
        val tripDay: String? = null,
        /** A payment alert's tap adds `&settlement=<id>` (M8 §9.10): that id, lowercase, when it's one. */
        val settlementId: String? = null,
    ) : DeepLink

    /**
     * `clearlist://addItems?listId=…&items=a,b,c&recipe=…` (ContentView.swift:592-605): [items] are the
     * comma-separated names, trimmed of spaces and tabs, blanks dropped (possibly none); [recipe] is null when empty.
     */
    public data class AddItems(
        val listId: String,
        val items: List<String>,
        val recipe: String?,
    ) : DeepLink

    /** `clearlist://recipe?code=…`: a shared recipe's ingredients go into a list (ContentView.swift:617-650). */
    public data class Recipe(
        val code: String,
    ) : DeepLink

    /**
     * `clearlist://shortcut/<intent>?…`, Android's own: a launcher shortcut or an App Action runs one of iOS's App
     * Intents (`ios/Clearlist/AppIntents*.swift`, which Siri and the Shortcuts app run). [name] is the intent as the
     * link spells it (iOS's type less "Intent": `StartShopping`, `AddToGroceryList`), [parameters] its parameters by
     * iOS's names. The app decides which names it knows and what each needs (`AppIntentRequest` in `:core:data`).
     */
    public data class Shortcut(
        val name: String,
        val parameters: Map<String, String>,
    ) : DeepLink

    public companion object {
        /** The route [link] names, or null for any other link (iOS ignores those). */
        public fun parse(link: String): DeepLink? {
            ShareLinks.joinToken(link)?.let { return Join(it) }
            val uri =
                try {
                    URI(link)
                } catch (_: URISyntaxException) {
                    return null
                }
            if (uri.scheme?.lowercase() != "clearlist") return null
            val params = queryItems(uri.rawQuery) ?: return null
            return when ((uri.host ?: uri.authority)?.lowercase()) {
                "additems" -> {
                    val listId = params["listId"]?.takeIf { it.isNotEmpty() } ?: return null
                    val items = params["items"]?.takeIf { it.isNotEmpty() } ?: return null
                    AddItems(
                        listId = listId,
                        items = items.split(',').map(SwiftText::trimmedOfSpaces).filter { it.isNotEmpty() },
                        recipe = params["recipe"]?.takeIf { it.isNotEmpty() },
                    )
                }
                "list" ->
                    params["id"]?.takeIf { it.isNotEmpty() }?.let {
                        OpenList(
                            it,
                            billId = Ids.parse(params["bill"])?.let(Ids::wire),
                            tripDay = tripDay(params["stop"], params["day"]),
                            settlementId = Ids.parse(params["settlement"])?.let(Ids::wire),
                        )
                    }
                "recipe" -> params["code"]?.takeIf { it.isNotEmpty() }?.let(::Recipe)
                // One path segment, the intent (URI decodes it).
                "shortcut" ->
                    uri.path
                        ?.trim('/')
                        ?.takeIf { it.isNotEmpty() && '/' !in it }
                        ?.let { Shortcut(it, params) }
                else -> null
            }
        }

        /** `<stop lowercase>|<day>` for a UUID and a real `yyyy-MM-dd` (the same check as `TripDayLink.parse`, which core/network can't see). */
        private fun tripDay(
            stop: String?,
            day: String?,
        ): String? {
            val id = Ids.parse(stop) ?: return null
            if (day == null || !isRealDay(day)) return null
            return "${Ids.wire(id)}|$day"
        }

        /** Four, two and two ASCII digits, and a date that exists. */
        private fun isRealDay(day: String): Boolean {
            if (day.length != 10 || day[4] != '-' || day[7] != '-') return false
            if (day.indices.any { it != 4 && it != 7 && day[it] !in '0'..'9' }) return false
            return try {
                LocalDate.of(day.substring(0, 4).toInt(), day.substring(5, 7).toInt(), day.substring(8, 10).toInt())
                true
            } catch (_: DateTimeException) {
                false
            }
        }

        /**
         * The query as iOS reads it into a dictionary (`URLComponents.queryItems`): names and values
         * percent-decoded, `+` kept as a plus, a name without `=` as an empty value, and the last of a repeated
         * name winning. Null when an escape is malformed (iOS can't build a URL from such a link).
         */
        private fun queryItems(rawQuery: String?): Map<String, String>? {
            val params = HashMap<String, String>()
            if (rawQuery.isNullOrEmpty()) return params
            for (part in rawQuery.split('&')) {
                if (part.isEmpty()) continue
                val name = decode(part.substringBefore('=')) ?: return null
                params[name] = decode(part.substringAfter('=', "")) ?: return null
            }
            return params
        }

        // The charset by name: Android has `decode(String, Charset)` only from API 33 (`:compat:lint` checks).
        private fun decode(text: String): String? =
            try {
                URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

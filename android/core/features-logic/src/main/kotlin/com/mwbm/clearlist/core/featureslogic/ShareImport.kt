package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemePrefix
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.TripType
import java.net.URLDecoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * What another app shares (iOS `SharedContent`, ShareViewController.swift:63-128): a page's title and its http(s)
 * URL. iOS reads them from the share's item (its title) and attachments (a URL, else plain text, which may itself be
 * a URL); Android's share sheet hands over `EXTRA_TEXT` and, from browsers, the page title as `EXTRA_SUBJECT`.
 */
public data class SharedContent(
    val title: String?,
    val url: String?,
) {
    public companion object {
        /** iOS's cap on shared text: an enormous paste would otherwise become thousands of rows. */
        public const val MAX_TEXT_LENGTH: Int = 20_000

        /**
         * Shared text (`text/plain`): iOS's plain-text attachment. The title is the share's own ([subject]), else the
         * text; the text is the URL when it is one, http or https only (never a `javascript:`, `file:` or custom
         * scheme). Both are capped at [MAX_TEXT_LENGTH] characters.
         */
        public fun ofText(
            text: String?,
            subject: String?,
        ): SharedContent {
            val loaded = text?.graphemePrefix(MAX_TEXT_LENGTH)
            val title = subject?.takeIf { it.isNotEmpty() }?.graphemePrefix(MAX_TEXT_LENGTH)
            return SharedContent(title ?: loaded ?: "", loaded?.let(::httpUrl))
        }

        /**
         * A shared link (`text/uri-list`): iOS's URL attachment, with only the share's own title ([subject]). The
         * first line that is an http(s) URL (RFC 2483 comments, `#`, skipped); iOS takes one web URL.
         */
        public fun ofUriList(
            text: String?,
            subject: String?,
        ): SharedContent {
            val url =
                text
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() && !it.startsWith("#") }
                    ?.firstNotNullOfOrNull(::httpUrl)
            return SharedContent(subject?.takeIf { it.isNotEmpty() }?.graphemePrefix(MAX_TEXT_LENGTH), url)
        }

        /** [text] as an http(s) URL when, trimmed of Swift's `.whitespacesAndNewlines`, it is one; else null. */
        public fun httpUrl(text: String): String? {
            val candidate = SwiftText.trimmed(text)
            val scheme = candidate.substringBefore(':', missingDelimiterValue = "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            return candidate.takeIf { host(it) != null }
        }

        /**
         * The URL's host as Foundation's `URL.host` gives it: as written, without user, port or an IPv6 address's
         * brackets; null without one.
         */
        public fun host(url: String): String? {
            val rest = url.substringAfter("://", missingDelimiterValue = "")
            val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
            val hostAndPort = authority.substringAfterLast('@')
            val host =
                if (hostAndPort.startsWith("[")) {
                    hostAndPort.substringAfter('[').substringBefore(']')
                } else {
                    hostAndPort.substringBefore(':')
                }
            return host.takeIf { it.isNotEmpty() }
        }

        /**
         * Foundation's `URL.lastPathComponent`: the path's last part, percent escapes decoded; "/" for the root, "" with
         * no path.
         */
        public fun lastPathComponent(url: String): String {
            val rest = url.substringAfter("://", missingDelimiterValue = url)
            val afterAuthority = rest.dropWhile { it != '/' && it != '?' && it != '#' }
            val path = afterAuthority.takeWhile { it != '?' && it != '#' }
            if (path.isEmpty()) return ""
            if (path.all { it == '/' }) return "/"
            val last = path.trimEnd('/').substringAfterLast('/')
            return try {
                // A "+" in a path is a plus, not a space.
                URLDecoder.decode(last.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                last
            }
        }
    }
}

/** One row of "Items to Add" (iOS `EditableItem`): its name, and whether it's ticked to add. */
public data class ShareItem(
    val key: Long,
    val name: String,
    val isSelected: Boolean = true,
)

/** A list the share can add to (iOS `ListSummary`): an open list the account can change. */
public data class ShareList(
    val id: String,
    val name: String,
    val accountScope: String,
    /** A project is never preselected. */
    val isProject: Boolean = false,
)

/**
 * A detected travel booking (iOS `TravelImportItem`, UtilitiesAppGroup.swift:102-112), which the app makes into a
 * trip and its packing list.
 */
public data class TravelImport(
    val destination: String,
    val startDate: Instant,
    val endDate: Instant,
    val tripTypeRaw: String,
    val weatherCategoryRaw: String,
    val rawText: String,
)

/**
 * The share sheet's state (iOS `ShareView`, ShareView.swift): the list to add to, the recipe the items come from, the
 * items, or the travel booking form when the text looks like one.
 */
public data class ShareForm(
    /** The shared title as iOS's `pageTitle` (a booking's text is kept from it). */
    val pageTitle: String,
    val lists: List<ShareList>,
    val selectedListId: String,
    val recipeName: String,
    val items: List<ShareItem>,
    val isTravelBooking: Boolean,
    val destination: String,
    val startDate: Instant,
    val endDate: Instant,
    val tripTypeRaw: String,
    val isAdding: Boolean = false,
) {
    /** Ticked rows with a name, trimmed; blank rows (an unused "Add Item") are left out. */
    val selectedItemNames: List<String>
        get() = items.filter { it.isSelected }.map { SwiftText.trimmed(it.name) }.filter { it.isNotEmpty() }

    /** "Add": a list, something to add, and not already adding. */
    val canAdd: Boolean get() = selectedListId.isNotEmpty() && selectedItemNames.isNotEmpty() && !isAdding

    /** "Create Packing List": a destination (as typed, iOS's `isEmpty`), and not already creating. */
    val canCreatePackingList: Boolean get() = destination.isNotEmpty() && !isAdding

    /** The list chosen, if it's still offered. */
    val selectedList: ShareList? get() = lists.firstOrNull { it.id == selectedListId }

    public fun toggle(key: Long): ShareForm = copy(items = items.map { if (it.key == key) it.copy(isSelected = !it.isSelected) else it })

    public fun rename(
        key: Long,
        name: String,
    ): ShareForm = copy(items = items.map { if (it.key == key) it.copy(name = name) else it })

    /** "Add Item": a new empty row, ticked (the screen focuses it). */
    public fun addItem(): ShareForm = copy(items = items + ShareItem(nextKey(), ""))

    public fun chooseList(id: String): ShareForm = copy(selectedListId = id)

    /** "Switch to Item Import". */
    public fun switchToItemImport(): ShareForm = copy(isTravelBooking = false)

    /** The key a new row gets. */
    public fun nextKey(): Long = (items.maxOfOrNull { it.key } ?: -1) + 1

    /**
     * What "Create Packing List" hands the app (iOS `createTravelImport`): the trip ends no earlier than it starts,
     * its weather is the destination's for the start's month, and the shared text is kept for reference, cut to
     * 2,000 characters.
     */
    public fun travelImport(zone: ZoneId = ZoneId.systemDefault()): TravelImport {
        val month = startDate.atZone(zone).monthValue
        return TravelImport(
            destination = destination,
            startDate = startDate,
            endDate = maxOf(endDate, startDate),
            tripTypeRaw = tripTypeRaw,
            weatherCategoryRaw = TravelParsing.weatherRaw(destination, month),
            rawText = pageTitle.graphemePrefix(ShareImport.MAX_RAW_TEXT),
        )
    }
}

/** How the share sheet starts (iOS `ShareView.setupInitialState`, ShareView.swift:276-314). */
public object ShareImport {
    /** A long article mustn't become thousands of rows. */
    public const val MAX_SEEDED_ITEMS: Int = 100
    public const val MAX_SEEDED_NAME_LENGTH: Int = 200

    /** The booking's text kept with the trip. */
    public const val MAX_RAW_TEXT: Int = 2_000

    /** The trip types the Travel Booking form offers, in iOS's order (iOS's picker tags are their raw values). */
    public val tripTypes: List<TripType> =
        listOf(
            TripType.BEACH,
            TripType.CITY,
            TripType.BUSINESS,
            TripType.ADVENTURE,
            TripType.SKI,
            TripType.CAMPING,
            TripType.ROAD_TRIP,
            TripType.CRUISE,
            TripType.FAMILY,
            TripType.GENERAL,
        )

    /** A trip's day as iOS's compact date picker writes it: the locale's medium date ("30 Oct 2026", "Oct 30, 2026"). */
    public fun dayText(
        date: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .withZone(zone)
            .format(date)

    /** The share sheet's preselected list (iOS `defaultDestinationID`): the grocery list when offered, else the first. */
    public fun defaultDestination(
        lists: List<ShareList>,
        groceryId: String,
    ): String =
        lists.firstOrNull { groceryId.isNotEmpty() && it.id.equals(groceryId, ignoreCase = true) }?.id
            ?: lists.firstOrNull { !it.isProject }?.id.orEmpty()

    /** What the items come from: the title, else the URL's last path part with its dashes as spaces. */
    public fun seed(content: SharedContent): String {
        val title = content.title.orEmpty()
        if (title.isNotEmpty()) return title
        return content.url?.let { SharedContent.lastPathComponent(it).replace("-", " ") }.orEmpty()
    }

    /**
     * The form as the sheet opens on [content]: the items split from the seed on commas and new lines (trimmed of
     * Swift's `.whitespacesAndNewlines`, blanks dropped, at most 100 of at most 200 characters), or for a single title
     * one item with the URL's host as the recipe; the travel form, filled in, when the seed looks like a booking (a
     * strong sign or two weaker ones), its dates today and five days on.
     */
    public fun start(
        content: SharedContent,
        lists: List<ShareList>,
        groceryId: String,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ShareForm {
        val seed = seed(content)
        val split =
            seed
                .split(',', '\n')
                .asSequence()
                .map { SwiftText.trimmed(it) }
                .filter { it.isNotEmpty() }
                .take(MAX_SEEDED_ITEMS)
                .map { it.graphemePrefix(MAX_SEEDED_NAME_LENGTH) }
                .toList()
        val (items, recipe) =
            if (split.size > 1) {
                split.mapIndexed { index, name -> ShareItem(index.toLong(), name) } to ""
            } else {
                // A single title: one item, with the page's host as the recipe.
                listOf(ShareItem(0, seed.graphemePrefix(MAX_SEEDED_NAME_LENGTH))) to content.url?.let(SharedContent::host).orEmpty()
            }
        val booking = TravelParsing.isLikelyBooking(seed)
        return ShareForm(
            pageTitle = content.title.orEmpty(),
            lists = lists,
            selectedListId = defaultDestination(lists, groceryId),
            recipeName = recipe,
            items = items,
            isTravelBooking = booking,
            destination = if (booking) TravelParsing.destination(seed).orEmpty() else "",
            startDate = now,
            endDate = now.atZone(zone).plusDays(5).toInstant(),
            tripTypeRaw = if (booking) TravelParsing.tripTypeRaw(seed) else TripType.CITY.raw,
        )
    }
}

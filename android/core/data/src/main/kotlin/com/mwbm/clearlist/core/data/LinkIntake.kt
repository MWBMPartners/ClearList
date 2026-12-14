package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.featureslogic.AppIntentHelpers
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.text.BreakIterator
import java.util.Locale

/**
 * The words on the confirmation sheet, the same on Android and iOS. Cancel is the escape: nothing is written until
 * Confirm. [DisplayNamePrompt] is a different sheet and is not this confirmation.
 */
public object LinkConfirmationCopy {
    public const val CANCEL: String = "Cancel"

    /** The join sheet. The list name and the sharer are not on it. */
    public const val JOIN: String = "Join this shared list"

    /** Export Analytics Data. A statement, like the other sheet titles. */
    public const val EXPORT: String = "Export your analytics data"

    /** A stored invite is dropped after this many seconds. The invite's own expiry is not known on the device. */
    public const val INVITE_TTL_SECONDS: Int = 24 * 60 * 60

    /**
     * An add-items link with more names than this, or any name longer than [MAX_ITEM_LENGTH], is rejected.
     * The same numbers are in IncomingLink.swift. Nothing is truncated: the link is refused.
     */
    public const val MAX_LINK_ITEMS: Int = 100

    /** One item name, in graphemes. The same cap as a bill line ([com.mwbm.clearlist.core.common.ServerBounds.BILL_LINE_NAME_LENGTH]). */
    public const val MAX_ITEM_LENGTH: Int = 200

    /** One item name, in UTF-16 code units. A grapheme can be one character plus a long run of combining marks. */
    public const val MAX_ITEM_UTF16: Int = 1000

    /** Every item name in one link or shortcut, in UTF-16 code units. Over this, the whole link is refused. */
    public const val MAX_ITEMS_UTF16: Int = 8_000

    /** Untrusted text in a sheet is kept to this many characters, then an ellipsis. */
    public const val QUOTED_LIMIT: Int = 40

    public fun addItems(
        count: Int,
        listName: String?,
        recipe: String?,
    ): String {
        val list = quote(listName) ?: "this list"
        val noun = if (count == 1) "item" else "items"
        val from = quote(recipe)?.let { " from $it" }.orEmpty()
        return "Add $count $noun$from to $list"
    }

    /** The host of [code] when [code] is an http(s) URL, parsed locally. Otherwise one generic sentence. */
    public fun recipe(code: String): String {
        val host = quote(httpHost(code)) ?: return "Import this shared recipe"
        return "Import a recipe from $host"
    }

    /**
     * [count] when the shortcut names items. The sentence stays the same and the count is added, the way
     * [addItems] states how many.
     */
    public fun shortcut(
        title: String,
        count: Int? = null,
    ): String {
        val name = quote(title) ?: "shortcut"
        val items =
            when (count) {
                null -> ""
                1 -> " with 1 item"
                else -> " with $count items"
            }
        return "Run the $name shortcut$items"
    }

    /**
     * False when [names] are too many, any name is over [MAX_ITEM_LENGTH] graphemes or [MAX_ITEM_UTF16] code units,
     * or the names together are over [MAX_ITEMS_UTF16]. Empty is fine. Nothing is truncated.
     */
    public fun acceptableNames(names: List<String>): Boolean {
        if (names.size > MAX_LINK_ITEMS) return false
        var total = 0
        for (name in names) {
            if (graphemeCount(name) > MAX_ITEM_LENGTH || name.length > MAX_ITEM_UTF16) return false
            total += name.length
            if (total > MAX_ITEMS_UTF16) return false
        }
        return true
    }

    /** The same count as iOS `String.count`: one grapheme, so an emoji is one and is not split. */
    public fun graphemeCount(text: String): Int {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        var count = 0
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            count++
            end = breaks.next()
        }
        return count
    }

    public fun button(action: PendingLinkAction): String =
        when (action) {
            is PendingLinkAction.Join -> "Join"
            is PendingLinkAction.AddItems ->
                if (action.link.items.size == 1) "Add 1 item" else "Add ${action.link.items.size} items"
            is PendingLinkAction.Recipe -> "Import recipe"
            is PendingLinkAction.Shortcut ->
                if (action.link.name.equals(AppIntent.GET_FULL_ANALYTICS_EXPORT.id, ignoreCase = true)) {
                    "Export"
                } else {
                    "Run shortcut"
                }
        }

    /**
     * One line, quoted. Walks code points, so an emoji is not split into surrogate halves. Control characters,
     * bidi overrides and isolates (U+202A–202E, U+2066–2069), and U+200B, U+200C and U+FEFF are removed. A ZWJ
     * (U+200D) stays only inside an emoji grapheme. Whitespace collapses to a single space. Longer than
     * [QUOTED_LIMIT] graphemes ends with an ellipsis inside curly quotes.
     */
    public fun quote(raw: String?): String? {
        if (raw == null) return null
        val kept =
            buildString {
                var pendingSpace = false
                var index = 0
                while (index < raw.length) {
                    val codePoint = raw.codePointAt(index)
                    index += Character.charCount(codePoint)
                    if (codePoint == ZWJ) {
                        appendCodePoint(codePoint)
                        pendingSpace = false
                        continue
                    }
                    if (dropped(codePoint)) continue
                    if (Character.isWhitespace(codePoint)) {
                        if (isNotEmpty()) pendingSpace = true
                        continue
                    }
                    if (pendingSpace) append(' ')
                    pendingSpace = false
                    appendCodePoint(codePoint)
                }
            }
        val text = dropZwjOutsideEmoji(kept).trim()
        if (text.isEmpty()) return null
        return "\u201C${capGraphemes(text, QUOTED_LIMIT)}\u201D"
    }

    private const val ZWJ: Int = 0x200D
    private const val ZWSP: Int = 0x200B
    private const val ZWNJ: Int = 0x200C
    private const val BOM: Int = 0xFEFF

    private fun dropped(codePoint: Int): Boolean {
        if (codePoint == ZWSP || codePoint == ZWNJ || codePoint == BOM) return true
        if (codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069) return true
        if (Character.isWhitespace(codePoint)) return false
        val type = Character.getType(codePoint).toByte()
        return type == Character.CONTROL ||
            type == Character.FORMAT ||
            type == Character.SURROGATE ||
            type == Character.PRIVATE_USE
    }

    /** A ZWJ between letters is removed. A ZWJ inside an emoji grapheme, such as a family, stays. */
    private fun dropZwjOutsideEmoji(text: String): String {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        val out = StringBuilder()
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            val grapheme = text.substring(start, end)
            out.append(if (grapheme.indexOf('\u200D') >= 0 && !emojiGrapheme(grapheme)) grapheme.replace("\u200D", "") else grapheme)
            start = end
            end = breaks.next()
        }
        return out.toString()
    }

    private fun emojiGrapheme(grapheme: String): Boolean {
        var index = 0
        while (index < grapheme.length) {
            val codePoint = grapheme.codePointAt(index)
            if (codePoint != ZWJ && codePoint != 0xFE0F && Character.isEmoji(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    private fun capGraphemes(
        text: String,
        limit: Int,
    ): String {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        val ends = ArrayList<Int>()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            ends.add(end)
            end = breaks.next()
        }
        if (ends.size <= limit) return text
        return text.substring(0, ends[limit - 2]) + "…"
    }

    private fun httpHost(code: String): String? {
        val uri =
            try {
                URI(code.trim())
            } catch (_: URISyntaxException) {
                return null
            }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        return uri.host?.takeIf { it.isNotEmpty() }
    }
}

/**
 * A link that would write (insert items, import a recipe, join or redeem a list, run a shortcut). It is shown and
 * not performed until Confirm. The AI & Automation switches do not skip it.
 */
public sealed interface PendingLinkAction {
    public val summary: String

    public data class Join(
        val token: String,
        override val summary: String,
    ) : PendingLinkAction

    public data class AddItems(
        val link: DeepLink.AddItems,
        override val summary: String,
    ) : PendingLinkAction

    public data class Recipe(
        val link: DeepLink.Recipe,
        override val summary: String,
    ) : PendingLinkAction

    public data class Shortcut(
        val link: DeepLink.Shortcut,
        override val summary: String,
    ) : PendingLinkAction
}

/** What one link asks for. A write is [Pending]. Opening a list is not a write. */
public sealed interface LinkDecision {
    public data class OpenList(
        val link: DeepLink.OpenList,
    ) : LinkDecision

    public data class Pending(
        val action: PendingLinkAction,
    ) : LinkDecision

    /** A widget link. It navigates. It does not write. */
    public data class Widget(
        val route: DeepLink.Widget,
    ) : LinkDecision

    /** A shortcut that does not write. It runs at once; there is no sheet. */
    public data class RunShortcut(
        val link: DeepLink.Shortcut,
    ) : LinkDecision
}

/**
 * [BookingInboxStore.EXTRA_ID] after the same check the inbox uses for a file name. Anything else is [Rejected] and
 * is not opened. Navigation only: confirming it is not required.
 */
public sealed interface BookingIntake {
    public data object Absent : BookingIntake

    public data class Open(
        val id: String,
    ) : BookingIntake

    public data object Rejected : BookingIntake
}

/** Whether an add-items link may write, and the name the sheet may show. */
public sealed interface ListAccess {
    /** [name] is null when the list's name is empty. The sheet then says "this list", and Confirm still adds. */
    public data class Writable(
        val name: String?,
    ) : ListAccess

    /** No visible copy. Hidden is the same as missing. */
    public data object Missing : ListAccess

    /** A visible copy the account can only view. */
    public data object ViewOnly : ListAccess

    /** The lookup could not be read. Nothing is added, and it is not reported as written. */
    public data object Unavailable : ListAccess
}

/** The list name a confirmation can show ("Add 12 items to Groceries"). Unknown names read as "this list". */
public fun interface LinkListNames {
    public suspend fun name(listId: String): String?

    /** [name] mapped to a writable list, or [ListAccess.Missing] when [name] is null. */
    public suspend fun access(listId: String): ListAccess =
        when (val found = name(listId)) {
            null -> ListAccess.Missing
            else -> ListAccess.Writable(found.ifBlank { null })
        }

    public companion object {
        public val UNKNOWN: LinkListNames = LinkListNames { null }
    }
}

/** The copy [ListLinkImports] would add to, or why it will not. */
public class VisibleListNames(
    private val store: ListStore,
    private val auth: AuthClient,
) : LinkListNames {
    override suspend fun name(listId: String): String? =
        when (val access = access(listId)) {
            is ListAccess.Writable -> access.name
            else -> null
        }

    override suspend fun access(listId: String): ListAccess {
        val id = Ids.parse(listId) ?: return ListAccess.Missing
        return try {
            val visible = store.copies(id).filter { it.isVisible(auth.accountScope) }
            if (visible.isEmpty()) return ListAccess.Missing
            val writable = visible.filter { !it.isSharedViewer }
            if (writable.isEmpty()) return ListAccess.ViewOnly
            val name =
                writable
                    .sortedBy { if (it.isSharedRemotely) 0 else 1 }
                    .first()
                    .name
                    .trim()
                    .ifEmpty { null }
            ListAccess.Writable(name)
        } catch (_: IOException) {
            ListAccess.Unavailable
        }
    }
}

/**
 * One parser for a link that opened the app, and for [BookingInboxStore.EXTRA_ID]. A malformed or unknown link is
 * null. A shortcut a web page opened is null: iOS's intents can't be run from a page. A shortcut the app doesn't
 * know, or that omits a parameter it requires, is null. A join is `clearlist://joinList` or https on the site
 * ([com.mwbm.clearlist.core.network.ShareLinks.joinToken]); http is not. A list id is a UUID (8-4-4-4-12, either
 * case: widgets and alerts emit iOS's uppercase form). The id is then the canonical lowercase
 * ([com.mwbm.clearlist.core.common.Ids.wire]) before it is stored or compared. An add-items link with too many
 * names, or a name past [LinkConfirmationCopy.MAX_ITEM_LENGTH], is refused whole.
 * The AI & Automation setting is not an input.
 */
public object LinkIntake {
    public fun decide(
        link: String,
        fromBrowser: Boolean = false,
        isSuppressed: (String) -> Boolean = { false },
    ): LinkDecision? {
        val route = DeepLink.parse(link) ?: return null
        if (route is DeepLink.OpenList && Ids.parse(route.listId) == null) return null
        if (route is DeepLink.AddItems && !acceptableItems(route)) return null
        return when (route) {
            is DeepLink.Join ->
                if (isSuppressed(route.token)) {
                    null
                } else {
                    LinkDecision.Pending(PendingLinkAction.Join(route.token, LinkConfirmationCopy.JOIN))
                }
            is DeepLink.OpenList -> LinkDecision.OpenList(route.copy(listId = canonicalListId(route.listId)))
            is DeepLink.Widget -> LinkDecision.Widget(route)
            is DeepLink.AddItems -> {
                val normalized = route.copy(listId = canonicalListId(route.listId))
                LinkDecision.Pending(
                    PendingLinkAction.AddItems(
                        normalized,
                        LinkConfirmationCopy.addItems(normalized.items.size, null, normalized.recipe),
                    ),
                )
            }
            is DeepLink.Recipe ->
                LinkDecision.Pending(PendingLinkAction.Recipe(route, LinkConfirmationCopy.recipe(route.code)))
            is DeepLink.Shortcut -> {
                if (fromBrowser) {
                    null
                } else {
                    AppIntentRequest.of(route)?.let { request ->
                        val names = shortcutItemNames(request)
                        if (names != null && !LinkConfirmationCopy.acceptableNames(names)) return null
                        val counted = names?.takeIf { it.isNotEmpty() }
                        if (request.intent.writes) {
                            val summary =
                                when {
                                    request.intent == AppIntent.GET_FULL_ANALYTICS_EXPORT -> LinkConfirmationCopy.EXPORT
                                    counted != null -> LinkConfirmationCopy.shortcut(request.intent.title, counted.size)
                                    else -> LinkConfirmationCopy.shortcut(request.intent.title)
                                }
                            LinkDecision.Pending(PendingLinkAction.Shortcut(route, summary))
                        } else {
                            LinkDecision.RunShortcut(route)
                        }
                    }
                }
            }
        }
    }

    /** Lowercase 8-4-4-4-12. [Ids.parse] has already required that shape, in either case. */
    private fun canonicalListId(raw: String): String = Ids.wire(checkNotNull(Ids.parse(raw)))

    /** False when the list id is not a UUID, or the names are too many or any one is too long. */
    private fun acceptableItems(route: DeepLink.AddItems): Boolean {
        if (Ids.parse(route.listId) == null) return false
        if (route.items.isEmpty()) return false
        return LinkConfirmationCopy.acceptableNames(route.items)
    }

    /** Item names a shortcut would split, or null when it doesn't take any. */
    private fun shortcutItemNames(request: AppIntentRequest): List<String>? {
        val phrase = request.parameters["itemNames"] ?: request.parameters["items"]
        if (phrase != null) return AppIntentHelpers.splitItemNames(phrase)
        val one = request.parameters["itemName"] ?: return null
        return listOf(one)
    }

    /** [present] is whether the extra was on the intent. A missing extra is [BookingIntake.Absent], not a rejection. */
    public fun booking(
        raw: String?,
        present: Boolean,
    ): BookingIntake {
        if (!present) return BookingIntake.Absent
        val id = raw?.takeIf { BOOKING_ID.matches(it) } ?: return BookingIntake.Rejected
        return BookingIntake.Open(id)
    }

    /** A lowercase UUID, the inbox file name ([BookingInboxStore] writes). Upper case, a path, or other text is not one. */
    private val BOOKING_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
}

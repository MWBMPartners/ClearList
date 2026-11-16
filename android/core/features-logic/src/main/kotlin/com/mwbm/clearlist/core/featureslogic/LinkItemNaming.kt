package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText

/** Names for items added from a link (iOS `LinkItemNaming`, UtilitiesLinkURL.swift:196-239). */
public object LinkItemNaming {
    /** The toast after a link item is added, whether its name came from the title or the host (UtilitiesLinkURL.swift:199). */
    public const val TOAST_TEXT: String = "Named from the link"

    /** How long the toast stays: 6 s, 15 s with a screen reader on so Rename can be reached (UtilitiesLinkURL.swift:202). */
    public fun toastSeconds(voiceOver: Boolean): Double = if (voiceOver) 15.0 else 6.0

    /**
     * The page's title with whitespace runs collapsed to one space, cut to the server's name length; the host when that
     * leaves nothing (UtilitiesLinkURL.swift:204-221). White_Space and controls collapse; zero-width characters stay, so
     * emoji joined with U+200D stay whole.
     */
    public fun name(
        title: String?,
        host: String,
    ): String {
        val collapsed = StringBuilder()
        var pendingSpace = false
        for (scalar in (title ?: "").codePoints().toArray()) {
            if (LinkUrl.isWhitespaceOrControl(scalar)) {
                pendingSpace = collapsed.isNotEmpty()
            } else {
                if (pendingSpace) collapsed.append(' ')
                pendingSpace = false
                collapsed.appendCodePoint(scalar)
            }
        }
        // A cut just after a space.
        val name = ServerBounds.text(collapsed.toString(), ServerBounds.NAME_LENGTH).trimEnd(' ')
        return name.ifEmpty { host }
    }

    /**
     * The name for a title that arrived after the item was added under its host: only while the item still has that
     * link and is still named after the host (a name the user changed is never overwritten), and only when the title
     * gives a different name. Null otherwise (UtilitiesLinkURL.swift:230-238). Compared as Swift's String compares.
     */
    public fun lateName(
        current: String,
        host: String,
        itemLink: String?,
        link: String,
        title: String?,
    ): String? {
        if (itemLink == null || !SwiftText.equivalent(itemLink, link) || !SwiftText.equivalent(current, host)) return null
        val named = name(title, host)
        return named.takeUnless { SwiftText.equivalent(it, host) }
    }
}

package com.mwbm.clearlist.feature.share

import com.mwbm.clearlist.core.data.UntrustedDisplayText
import com.mwbm.clearlist.core.data.inbox.InboxShareInput

/**
 * What the confirm sheet may show of a share. Untrusted text goes through [UntrustedDisplayText]: control
 * characters, bidi overrides and isolates, and the zero-width marks are removed, whitespace collapses, and a
 * long line ends with an ellipsis. Nothing here is written; the capture still saves the original share after
 * the person confirms.
 */
internal object SharePreview {
    const val LIMIT: Int = 40

    fun of(inputs: List<InboxShareInput>): String? {
        val raw =
            inputs.firstNotNullOfOrNull { input ->
                when (input) {
                    is InboxShareInput.Text -> input.text.takeIf { it.isNotBlank() } ?: input.title
                    is InboxShareInput.Stream -> input.name
                }
            }
        return sanitize(raw)
    }

    fun sanitize(raw: String?): String? = UntrustedDisplayText.sanitize(raw, LIMIT)
}

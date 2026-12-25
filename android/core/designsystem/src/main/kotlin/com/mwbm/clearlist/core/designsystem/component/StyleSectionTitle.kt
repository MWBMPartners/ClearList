package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

/**
 * A section's title in the style (iOS `StyleSectionTitle`, ViewsComponentsStyleKit.swift:236-280): Native and Compact
 * small capitals, Ledger capitals over its black rule, Tint and Soft a plain semibold label, all in textSecondary.
 * [detail] sits at the trailing edge (Compact's "13 open", Ledger's "0 / 8"). TalkBack reads it as a heading, with
 * the title as written rather than in capitals; [labelledByParent] when it's the face of a labelled button (iOS's
 * label reads in place of it, and the title would be a stop of its own inside the button), when its words are hidden.
 * [hasRule]: false leaves Ledger's rule to a header with more than the title in it.
 */
@Composable
public fun StyleSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    labelledByParent: Boolean = false,
    hasRule: Boolean = true,
) {
    val tokens = ClearlistTheme.tokens
    val metrics = tokens.metrics.sectionTitle
    val color = tokens.colors.textSecondary
    val words = if (labelledByParent) Modifier.semantics { hideFromAccessibility() } else Modifier
    Column(if (labelledByParent) modifier else modifier.semantics(mergeDescendants = true) { heading() }) {
        Row(Modifier.padding(bottom = if (hasRule) metrics.ruleGap else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                if (metrics.uppercase) title.uppercase() else title,
                Modifier.weight(1f).semantics { contentDescription = title }.then(words),
                style = metrics.text.style(color),
            )
            if (detail != null) {
                // HStack(spacing: 5) around SwiftUI's Spacer(minLength: 8).
                Spacer(Modifier.width(DETAIL_GAP))
                BasicText(detail, words, style = metrics.detail.style(color), maxLines = 1)
            }
        }
        metrics.rule?.takeIf { hasRule }?.let { Box(Modifier.fillMaxWidth().height(1.dp).background(it)) }
    }
}

private val DETAIL_GAP = 5.dp + 8.dp + 5.dp

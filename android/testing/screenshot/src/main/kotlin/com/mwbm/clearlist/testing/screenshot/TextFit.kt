package com.mwbm.clearlist.testing.screenshot

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

/**
 * How text fits the main screens at large sizes (M14a, and the largest font and display size on the emulator in
 * iteration 115): all the app's sizes are in sp, iOS's fixed-size text included (inventory §3.6), so at font scale 2.0
 * everything doubles. A line may wrap, or end in "…" where iOS also limits it to a line, but never lose letters, split a
 * word or run into its neighbour.
 */
public object TextFit {
    /** Every text on screen (every window) that is cut off, splits a word or runs into the next. */
    public fun problems(
        compose: SemanticsNodeInteractionsProvider,
        density: Density,
    ): List<String> {
        val texts =
            compose
                .onAllNodes(isRoot(), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { it.descendants() }
                .mapNotNull { node -> layout(node)?.let { node to it } }
        return texts.mapNotNull { (node, layout) ->
            clipped(node, layout)
        } + texts.mapNotNull { (node, layout) -> splitWord(node, layout) } +
            touching(texts, density)
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

    /** What [node] laid out, if it is text. */
    public fun layout(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull()
    }

    private fun text(
        node: SemanticsNode,
        layout: TextLayoutResult,
    ) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: layout.layoutInput.text.text

    /** Text cut off: a line wider than its box, more than half a line below it, or words lost past its last line with no "…". */
    public fun clipped(
        node: SemanticsNode,
        layout: TextLayoutResult,
    ): String? {
        if (layout.layoutInput.overflow == TextOverflow.Ellipsis || layout.layoutInput.overflow == TextOverflow.Visible) return null
        val height = layout.size.height.toFloat()
        // A line wider than the box (letters past its sides), or more than half below its bottom. A centred line can
        // measure a pixel wider than the box Compose rounds its text to (Done Shopping at 320 dp: 395 in 394, drawn
        // whole), so a pixel is allowed.
        val width = layout.size.width.toFloat()
        val acrossCut = (0 until layout.lineCount).any { line -> layout.getLineRight(line) - layout.getLineLeft(line) > width + 1f }
        val linesCut =
            (0 until layout.lineCount).count { line ->
                val bottom = layout.getLineBottom(line)
                bottom - height > (bottom - layout.getLineTop(line)) / 2
            }
        // Words past its last line, maxLines reached with no "…" to say so.
        val wordsCut = layout.multiParagraph.didExceedMaxLines
        return if (acrossCut || linesCut > 0 || wordsCut) {
            val paragraph = layout.multiParagraph
            "\"${text(node, layout)}\" is cut off (${layout.size}, ${paragraph.width}×${paragraph.height}, lines ${layout.lineCount}, " +
                "across $acrossCut, lines cut $linesCut, words cut $wordsCut)"
        } else {
            null
        }
    }

    /**
     * A word split across two lines: its box is narrower than the word, as "Automatio / n" was in Settings ▸ AI &
     * Automation and "0.0 / 0" in Item Details' price at the largest font and display size.
     */
    public fun splitWord(
        node: SemanticsNode,
        layout: TextLayoutResult,
    ): String? {
        val text = layout.layoutInput.text.text
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (end <= 0 || end >= text.length) continue
            if (text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()) {
                return "\"${text(node, layout)}\" splits \"${wordAround(text, end)}\" across lines (${layout.size})"
            }
        }
        return null
    }

    private fun wordAround(
        text: String,
        at: Int,
    ): String {
        var start = at
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = at
        while (end < text.length && !text[end].isWhitespace()) end++
        return text.substring(start, end)
    }

    /**
     * A text that runs into the next one on its line, with less than [GAP] between them: a row's label and its value
     * ("CreatedNov 4, 2026", "Category📦 Other") once the two no longer fit side by side. Texts set beside another, with
     * the space or separator in their words (Ledger's "Suggested: ", an item's "· Due Fri"), are meant to touch.
     */
    public fun touching(
        texts: List<Pair<SemanticsNode, TextLayoutResult>>,
        density: Density,
    ): List<String> {
        val gap = with(density) { GAP.toPx() }
        // Where each is laid out, whole: a row scrolled below the screen's edge still counts.
        val shown = texts.filter { (node, _) -> node.size.width > 0 && node.size.height > 0 }
        return shown.flatMap { (a, layoutA) ->
            val textA = layoutA.layoutInput.text.text
            shown.mapNotNull { (b, layoutB) ->
                val textB = layoutB.layoutInput.text.text
                val boxA = Rect(a.positionInRoot, a.size.toSize())
                val boxB = Rect(b.positionInRoot, b.size.toSize())
                val overlap = minOf(boxA.bottom, boxB.bottom) - maxOf(boxA.top, boxB.top)
                val sameLine = a.root === b.root && overlap > minOf(boxA.height, boxB.height) / 2
                val apart = boxB.left - boxA.right
                val meantTo = textA.endsWith(" ") || textB.firstOrNull()?.let { it.isWhitespace() || it in "·,.:)" } == true
                if (a.id != b.id && sameLine && apart > -0.5f && apart < gap && !meantTo && textA.isNotBlank() && textB.isNotBlank()) {
                    "\"$textA\" runs into \"$textB\" (${apart / density.density} dp apart)"
                } else {
                    null
                }
            }
        }
    }

    private val GAP = 4.dp
}

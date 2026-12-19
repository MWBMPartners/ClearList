package com.mwbm.clearlist.widget

import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** The text views under [view]. */
internal fun texts(view: View): List<TextView> =
    when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

/** The ones showing words. */
internal fun shown(frame: ViewGroup): List<TextView> = texts(frame).filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }

/**
 * Every line whole: no line wider than its box, and no more lines than the box holds (more than half a line below it is cut off, as
 * TextFit allows). With [allowEllipsis] false, nothing ended in "…" either; a name that is meant to shorten on one line says it may.
 */
internal fun problems(
    frame: ViewGroup,
    allowEllipsis: Boolean = false,
): List<String> =
    shown(frame).flatMap { view ->
        val layout = view.layout ?: return@flatMap listOf("\"${view.text}\" has no layout")
        val room = view.width - view.totalPaddingLeft - view.totalPaddingRight
        buildList {
            for (line in 0 until layout.lineCount) {
                if (!allowEllipsis && layout.getEllipsisCount(line) > 0) add("\"${view.text}\" ends in an ellipsis")
                if (layout.getLineWidth(line) >
                    room + 1f
                ) {
                    add("\"${view.text}\" is wider than its box (${layout.getLineWidth(line)} > $room)")
                }
            }
            val line = layout.height / layout.lineCount.coerceAtLeast(1)
            if (layout.height - view.height > line / 2) add("\"${view.text}\" is cut off below (${layout.height} in ${view.height})")
        }
    }

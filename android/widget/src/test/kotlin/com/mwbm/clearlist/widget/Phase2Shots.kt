package com.mwbm.clearlist.widget

import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver

/** The six looks every widget follows (the five styles and Material You), light and dark (docs/widgets/DESIGN.md §11.4). */
internal val PHASE2_LOOKS: List<WidgetStyleChoice> =
    listOf(
        WidgetStyleChoice.NATIVE,
        WidgetStyleChoice.LEDGER,
        WidgetStyleChoice.TINT,
        WidgetStyleChoice.SOFT,
        WidgetStyleChoice.COMPACT,
        WidgetStyleChoice.MATERIAL_YOU,
    )

/** The runner's parameters: each look, light then dark. */
internal fun lookParameters(): List<Array<Any>> =
    PHASE2_LOOKS.flatMap { look -> listOf(arrayOf<Any>(look.raw, false), arrayOf<Any>(look.raw, true)) }

internal fun lookOfChoice(raw: String): WidgetLook = WidgetStyleResolver.look(WidgetStyleChoice.fromRaw(raw), appStyleRaw = null)

/** `src/test/screenshots/<widget>/<widget>-<state>-<style>-<mode>.png` (§11.4). */
internal fun shotPath(
    widget: String,
    state: String,
    choiceRaw: String,
    dark: Boolean,
): String = "src/test/screenshots/$widget/$widget-$state-${choiceRaw.lowercase()}-${if (dark) "dark" else "light"}.png"

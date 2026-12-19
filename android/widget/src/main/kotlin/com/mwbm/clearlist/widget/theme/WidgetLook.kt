package com.mwbm.clearlist.widget.theme

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.color.ColorProvider
import androidx.glance.color.ColorProviders
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.designsystem.ClearlistColors
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.designsystem.SystemColors
import com.mwbm.clearlist.core.featureslogic.WidgetRingColor

/*
 * How a widget looks (docs/widgets/DESIGN.md W3, W4, W8 and §3): the person's choice for one widget, the rule that turns
 * it and the app's style into a look, and the palette and sizes of each look. Pure, but for the Material You palette,
 * which reads the system's colours.
 */

/** The widget's Glance state: its style choice and the keyguard Hide switch (DESIGN W3). Neither key set reads as the defaults. */
internal object WidgetStateKeys {
    /** `clearlist.widget.style`: a [WidgetStyleChoice.raw]. Absent: Match App. */
    val STYLE: Preferences.Key<String> = stringPreferencesKey("clearlist.widget.style")

    /** `clearlist.widget.hideLocked`: names hidden on a keyguard host (DESIGN W25, drawn from Phase 2). Absent: off. */
    val HIDE_LOCKED: Preferences.Key<Boolean> = booleanPreferencesKey("clearlist.widget.hideLocked")

    /** `clearlist.widget.groupID`: the group the Group widget shows (iOS `SelectGroupIntent.group`); absent: the first group. */
    val GROUP_ID: Preferences.Key<String> = stringPreferencesKey("clearlist.widget.groupID")

    /** `clearlist.widget.choresShow`: a `ChoresModel.Mode.raw` (iOS `ChoresWidgetIntent.show`). Absent: automatic. */
    val CHORES_SHOW: Preferences.Key<String> = stringPreferencesKey("clearlist.widget.choresShow")
}

/** What the Style row of a widget's chooser offers: Match App (the default), Material You, or one of the five styles. */
internal enum class WidgetStyleChoice(
    val raw: String,
) {
    MATCH_APP("matchApp"),
    MATERIAL_YOU("materialYou"),
    NATIVE("native"),
    LEDGER("ledger"),
    TINT("tint"),
    SOFT("soft"),
    COMPACT("compact"),
    ;

    companion object {
        /** A saved choice; none, or one this version doesn't know, is Match App. */
        fun fromRaw(raw: String?): WidgetStyleChoice = entries.firstOrNull { it.raw == raw } ?: MATCH_APP
    }
}

/** The look a widget draws in: one of the five styles, or Material You. */
internal enum class LookStyle(
    /** The design-system style whose colours and list shades it draws with (Material You takes Native's list shades). */
    val style: ClearlistStyle,
) {
    NATIVE(ClearlistStyle.NATIVE),
    LEDGER(ClearlistStyle.LEDGER),
    TINT(ClearlistStyle.TINT),
    SOFT(ClearlistStyle.SOFT),
    COMPACT(ClearlistStyle.COMPACT),
    MATERIAL_YOU(ClearlistStyle.NATIVE),
}

/** Which face the counts take: Android draws every style in the system sans, and Ledger's and Compact's counts in monospace (DESIGN W5). */
internal enum class TypefaceKind { SANS, MONO_COUNTS }

/** The result of [WidgetStyleResolver.look] (DESIGN W4): Android's launcher always fills, so [fills] is true. */
internal data class WidgetLook(
    val style: LookStyle,
    val fills: Boolean,
    val typeface: TypefaceKind,
) {
    companion object {
        /** Native, as every widget drew before styles. */
        val NATIVE: WidgetLook = WidgetLook(LookStyle.NATIVE, fills = true, typeface = TypefaceKind.SANS)
    }
}

/** DESIGN W4, as Android draws it. */
internal object WidgetStyleResolver {
    /** Material You needs the system's dynamic colours, which Android 12 introduced. */
    const val MATERIAL_YOU_SDK: Int = Build.VERSION_CODES.S

    /**
     * The look of a widget whose person chose [choice], while the app's style is [appStyleRaw] (`AppStyle.raw`; unknown is
     * Native). Match App takes the app's style. Material You takes the system's colours, and below Android 12 is Native.
     */
    fun look(
        choice: WidgetStyleChoice,
        appStyleRaw: String?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): WidgetLook {
        val style =
            when (choice) {
                WidgetStyleChoice.MATCH_APP -> of(ClearlistStyle.fromRaw(appStyleRaw))
                WidgetStyleChoice.MATERIAL_YOU -> if (sdkInt >= MATERIAL_YOU_SDK) LookStyle.MATERIAL_YOU else LookStyle.NATIVE
                WidgetStyleChoice.NATIVE -> LookStyle.NATIVE
                WidgetStyleChoice.LEDGER -> LookStyle.LEDGER
                WidgetStyleChoice.TINT -> LookStyle.TINT
                WidgetStyleChoice.SOFT -> LookStyle.SOFT
                WidgetStyleChoice.COMPACT -> LookStyle.COMPACT
            }
        val mono = style == LookStyle.LEDGER || style == LookStyle.COMPACT
        return WidgetLook(style, fills = true, typeface = if (mono) TypefaceKind.MONO_COUNTS else TypefaceKind.SANS)
    }

    private fun of(style: ClearlistStyle): LookStyle =
        when (style) {
            ClearlistStyle.NATIVE -> LookStyle.NATIVE
            ClearlistStyle.LEDGER -> LookStyle.LEDGER
            ClearlistStyle.TINT -> LookStyle.TINT
            ClearlistStyle.SOFT -> LookStyle.SOFT
            ClearlistStyle.COMPACT -> LookStyle.COMPACT
        }
}

/** How a checkbox or marker is shaped. */
internal enum class Shape { CIRCLE, SQUARE }

/**
 * Sizes and shapes of a look at each family (DESIGN §3.3; dp for pt, Compact's values where they differ). Text keeps its
 * points whatever the font scale, as the widget's always has.
 */
internal data class WidgetMetrics(
    /** Small: the ring's diameter and stroke, its centre count and caption, its caps. */
    val ringPoints: Float,
    val ringStroke: Float,
    val roundCaps: Boolean,
    val countPoints: Float,
    val captionPoints: Float,
    /** The list marker's diameter before the name: null for none. */
    val markerPoints: Float?,
    /** Medium and large: rows to show (before a countdown takes one), their text and emoji sizes and their heights. */
    val mediumRows: Int,
    val largeRows: Int,
    val mediumText: Float,
    val mediumEmoji: Float,
    val mediumRowHeight: Dp,
    val largeText: Float,
    val largeEmoji: Float,
    val largeRowHeight: Dp,
    val mediumName: Float,
    val largeName: Float,
    /** A large row's checkbox: size, outline and shape. */
    val checkboxPoints: Float,
    val checkboxStroke: Float,
    val checkboxShape: Shape,
    /** The header's rule, and the hairline between rows, in dp (0: none). */
    val headerRule: Dp,
    val rowSeparators: Boolean,
    /** The large footer's bar: its height, and whether its ends are round. */
    val barHeight: Dp,
    val barRound: Boolean,
    /** Native's accent line at the foot of the medium widget. */
    val accentLine: Boolean,
    /** Soft's panel behind the rows, and its corner. */
    val panelRadius: Dp?,
) {
    companion object {
        fun of(style: LookStyle): WidgetMetrics {
            val compact = style == LookStyle.COMPACT
            val ledger = style == LookStyle.LEDGER
            val native = style == LookStyle.NATIVE || style == LookStyle.MATERIAL_YOU
            return WidgetMetrics(
                ringPoints = if (compact) 76f else 82f,
                ringStroke =
                    when (style) {
                        LookStyle.NATIVE, LookStyle.MATERIAL_YOU -> 7f
                        LookStyle.LEDGER -> 1.5f
                        LookStyle.TINT -> 8f
                        LookStyle.SOFT -> 9f
                        LookStyle.COMPACT -> 5f
                    },
                roundCaps = !ledger,
                countPoints =
                    if (compact) {
                        22f
                    } else if (style == LookStyle.TINT) {
                        26f
                    } else {
                        24f
                    },
                captionPoints = 11f,
                markerPoints =
                    if (native) {
                        8f
                    } else if (compact) {
                        6f
                    } else {
                        null
                    },
                mediumRows = if (compact) 5 else 4,
                largeRows = if (compact) 12 else 8,
                mediumText = if (compact) 12f else 13f,
                mediumEmoji = if (compact) 13f else 15f,
                mediumRowHeight = if (compact) 18.dp else 22.dp,
                largeText = if (compact) 13f else 14f,
                largeEmoji = if (compact) 12f else 14f,
                largeRowHeight = if (compact) 19.dp else 25.dp,
                mediumName = if (compact) 13f else 15f,
                largeName = if (compact) 15f else 17f,
                checkboxPoints = if (compact) 13f else 15f,
                checkboxStroke =
                    when (style) {
                        LookStyle.LEDGER -> 1f
                        LookStyle.SOFT -> 2f
                        else -> 1.5f
                    },
                checkboxShape = if (ledger) Shape.SQUARE else Shape.CIRCLE,
                headerRule =
                    when (style) {
                        LookStyle.LEDGER -> 1.dp
                        LookStyle.TINT, LookStyle.SOFT -> 0.dp
                        else -> 0.5.dp
                    },
                rowSeparators = ledger || compact,
                barHeight =
                    when (style) {
                        LookStyle.LEDGER -> 1.dp
                        LookStyle.SOFT -> 6.dp
                        LookStyle.COMPACT -> 3.dp
                        else -> 5.dp
                    },
                barRound = !ledger,
                accentLine = native,
                panelRadius = if (style == LookStyle.SOFT) 18.dp else null,
            )
        }
    }
}

/**
 * Every role of a look in full colour (DESIGN §3.1), each a day and night pair the launcher switches by itself. A role a
 * style doesn't draw is null. [list] is the list's own hex: the colours drawn from it follow the list.
 */
internal class WidgetPalette(
    val container: ColorProvider,
    val text: ColorProvider,
    val textSecondary: ColorProvider,
    val textTicked: ColorProvider,
    val marker: ColorProvider?,
    val ringProgress: ColorProvider,
    val ringTrack: ColorProvider,
    val headerRule: ColorProvider?,
    val rowSeparator: ColorProvider?,
    val checkboxOutline: ColorProvider,
    val checkboxTicked: ColorProvider,
    val pending: ColorProvider,
    val chipFill: ColorProvider?,
    val chipText: ColorProvider,
    val chipBorder: ColorProvider?,
    val plusFill: ColorProvider?,
    val plusGlyph: ColorProvider,
    val plusBorder: ColorProvider?,
    val approveFill: ColorProvider?,
    val approveGlyph: ColorProvider,
    val panel: ColorProvider?,
    val notice: ColorProvider,
    val barFill: ColorProvider,
    val barTrack: ColorProvider,
    /** The list's colour as text and countdown (white on Tint, the ink on Ledger). */
    val accentText: ColorProvider,
    /** Native's accent line at the foot of the medium widget. */
    val accentLine: ColorProvider,
) {
    companion object {
        /** Native's container, `.fill.tertiary` as iOS measured it (#EFEFF0, #1C1C1F); the old `WidgetColors.background`. */
        private val NATIVE_CONTAINER_DAY = Color(0xFFEFEFF0)
        private val NATIVE_CONTAINER_NIGHT = Color(0xFF1C1C1F)

        /** The large bar's `.quaternary` track on Native, as iOS measured it (#8A8A8E, #6C6C70). */
        private val NATIVE_TRACK_DAY = Color(0xFF8A8A8E)
        private val NATIVE_TRACK_NIGHT = Color(0xFF6C6C70)

        private fun pair(
            day: Color,
            night: Color,
        ): ColorProvider = ColorProvider(day = day, night = night)

        private fun Color.at(alpha: Float): Color = copy(alpha = this.alpha * alpha)

        private val WHITE = Color.White

        /** The palette of [look] for a list coloured [listHex] (the five styles; Material You is [materialYou]). */
        fun of(
            look: LookStyle,
            listHex: String,
        ): WidgetPalette {
            if (look == LookStyle.MATERIAL_YOU) error("Material You takes the system's colours: WidgetPalette.materialYou")
            val style = look.style
            val d = ClearlistColors.of(style, false)
            val n = ClearlistColors.of(style, true)
            val ld = ListColors.of(listHex, style, false)
            val ln = ListColors.of(listHex, style, true)
            val warning = pair(Color(0xFFB35300), Color(0xFFFF9F0A))

            fun both(pick: (ClearlistColors) -> Color): ColorProvider = pair(pick(d), pick(n))
            return when (look) {
                LookStyle.NATIVE ->
                    WidgetPalette(
                        container = pair(NATIVE_CONTAINER_DAY, NATIVE_CONTAINER_NIGHT),
                        text = both { it.text },
                        textSecondary = both { it.textSecondary },
                        textTicked = both { it.textTertiary },
                        marker = pair(ld.base, ln.base),
                        ringProgress = pair(ld.base, ln.base),
                        ringTrack = pair(ld.base.at(0.18f), ln.base.at(0.18f)),
                        headerRule = both { it.separator },
                        rowSeparator = null,
                        checkboxOutline = pair(ld.base.at(0.6f), ln.base.at(0.6f)),
                        checkboxTicked = pair(ld.base, ln.base),
                        pending = both { it.textSecondary },
                        chipFill = both { it.field },
                        chipText = both { it.textSecondary },
                        chipBorder = null,
                        plusFill = pair(ld.base, ln.base),
                        plusGlyph = pair(ld.onBase, ln.onBase),
                        plusBorder = null,
                        approveFill = null,
                        approveGlyph = pair(ld.base, ln.base),
                        panel = null,
                        notice = warning,
                        barFill = pair(ld.base, ln.base),
                        barTrack = pair(NATIVE_TRACK_DAY, NATIVE_TRACK_NIGHT),
                        accentText = pair(ld.base, ln.base),
                        accentLine = pair(ld.base, ln.base),
                    )
                LookStyle.LEDGER ->
                    WidgetPalette(
                        container = both { it.canvas },
                        text = both { it.text },
                        textSecondary = both { it.textSecondary },
                        textTicked = both { it.textTertiary },
                        marker = null,
                        ringProgress = both { it.text },
                        ringTrack = both { it.separator },
                        headerRule = both { it.rule },
                        rowSeparator = both { it.separator },
                        checkboxOutline = both { it.text },
                        checkboxTicked = both { it.text },
                        pending = both { it.text },
                        chipFill = null,
                        chipText = both { it.textSecondary },
                        chipBorder = both { it.separator },
                        plusFill = null,
                        plusGlyph = both { it.text },
                        plusBorder = both { it.rule },
                        approveFill = null,
                        approveGlyph = both { it.text },
                        panel = null,
                        notice = warning,
                        barFill = both { it.text },
                        barTrack = both { it.separator },
                        accentText = both { it.text },
                        accentLine = both { it.text },
                    )
                LookStyle.TINT -> {
                    val white = pair(WHITE, WHITE)
                    val fade = { alpha: Float -> pair(WHITE.at(alpha), WHITE.at(alpha)) }
                    WidgetPalette(
                        container = pair(ld.widgetFill, ln.widgetFill),
                        text = white,
                        textSecondary = fade(0.85f),
                        textTicked = fade(0.55f),
                        marker = null,
                        ringProgress = white,
                        ringTrack = fade(0.25f),
                        headerRule = null,
                        rowSeparator = null,
                        checkboxOutline = fade(0.85f),
                        checkboxTicked = white,
                        pending = fade(0.85f),
                        chipFill = fade(0.18f),
                        chipText = white,
                        chipBorder = null,
                        plusFill = white,
                        plusGlyph = pair(ld.widgetFill, ln.widgetFill),
                        plusBorder = null,
                        approveFill = white,
                        approveGlyph = pair(ld.widgetFill, ln.widgetFill),
                        panel = null,
                        notice = white,
                        barFill = white,
                        barTrack = fade(0.25f),
                        accentText = white,
                        accentLine = white,
                    )
                }
                LookStyle.SOFT ->
                    WidgetPalette(
                        container = both { it.canvas },
                        text = both { it.text },
                        textSecondary = both { it.textSecondary },
                        textTicked = both { it.textTertiary },
                        marker = null,
                        ringProgress = pair(ld.pastel, ln.pastel),
                        ringTrack = both { it.track },
                        headerRule = null,
                        rowSeparator = null,
                        checkboxOutline = pair(ld.pastel, ln.pastel),
                        checkboxTicked = pair(ld.pastel, ln.pastel),
                        pending = both { it.textSecondary },
                        chipFill = both { it.surface },
                        chipText = both { it.textSecondary },
                        chipBorder = null,
                        plusFill = pair(ld.pastel, ln.pastel),
                        plusGlyph = pair(ld.ink, ln.ink),
                        plusBorder = null,
                        approveFill = pair(ld.pastel, ln.pastel),
                        approveGlyph = pair(ld.ink, ln.ink),
                        panel = both { it.surface },
                        notice = warning,
                        barFill = pair(ld.pastel, ln.pastel),
                        barTrack = both { it.track },
                        accentText = pair(ld.base, ln.base),
                        accentLine = pair(ld.base, ln.base),
                    )
                LookStyle.COMPACT ->
                    WidgetPalette(
                        container = both { it.surface },
                        text = both { it.text },
                        textSecondary = both { it.textSecondary },
                        textTicked = both { it.textTertiary },
                        marker = pair(ld.base, ln.base),
                        ringProgress = pair(ld.base, ln.base),
                        ringTrack = both { it.track },
                        headerRule = both { it.separator },
                        rowSeparator = both { it.separator },
                        checkboxOutline = pair(ld.base, ln.base),
                        checkboxTicked = pair(ld.base, ln.base),
                        pending = both { it.textSecondary },
                        chipFill = both { it.field },
                        chipText = both { it.textSecondary },
                        chipBorder = null,
                        plusFill = both { it.accentFill },
                        plusGlyph = both { it.onAccentFill },
                        plusBorder = null,
                        approveFill = both { it.accentFill },
                        approveGlyph = both { it.onAccentFill },
                        panel = null,
                        notice = warning,
                        barFill = pair(ld.base, ln.base),
                        barTrack = both { it.track },
                        accentText = pair(ld.base, ln.base),
                        accentLine = pair(ld.base, ln.base),
                    )
                LookStyle.MATERIAL_YOU -> error("unreachable")
            }
        }

        /**
         * Material You (DESIGN W8): the roles on the system's [colors], from Android 12. The container is `widgetBackground`,
         * text `onSurface` and `onSurfaceVariant`, the ring and "+" `primary`, the track `secondaryContainer`, chips
         * `surfaceVariant` and rules `outline`. The list's colour stays its Native shade where it is a dot, and is drawn
         * in `primary` elsewhere.
         */
        fun materialYou(
            colors: ColorProviders,
            listHex: String,
        ): WidgetPalette {
            val native = of(LookStyle.NATIVE, listHex)
            return WidgetPalette(
                container = colors.widgetBackground,
                text = colors.onSurface,
                textSecondary = colors.onSurfaceVariant,
                textTicked = colors.onSurfaceVariant,
                marker = native.marker,
                ringProgress = colors.primary,
                ringTrack = colors.secondaryContainer,
                headerRule = colors.outline,
                rowSeparator = null,
                checkboxOutline = colors.outline,
                checkboxTicked = colors.primary,
                pending = colors.onSurfaceVariant,
                chipFill = colors.surfaceVariant,
                chipText = colors.onSurfaceVariant,
                chipBorder = null,
                plusFill = colors.primary,
                plusGlyph = colors.onPrimary,
                plusBorder = null,
                approveFill = null,
                approveGlyph = colors.primary,
                panel = null,
                notice = native.notice,
                barFill = colors.primary,
                barTrack = colors.secondaryContainer,
                accentText = colors.primary,
                accentLine = colors.primary,
            )
        }

        /** The small ring's colour: the list's, or SwiftUI's orange and red near and over the budget. */
        fun ring(
            palette: WidgetPalette,
            color: WidgetRingColor,
            darkMode: Boolean,
        ): ColorProvider =
            when (color) {
                WidgetRingColor.ACCENT -> palette.ringProgress
                WidgetRingColor.ORANGE -> ColorProvider(SystemColors.of(darkMode).orange)
                WidgetRingColor.RED -> ColorProvider(SystemColors.of(darkMode).red)
            }
    }
}

/** [this] resolved as the launcher resolves it now. */
internal fun ColorProvider.resolve(context: Context): Color = getColor(context)

/** [this] at [alpha] of its own opacity. */
internal fun Color.faded(alpha: Float): Color = copy(alpha = this.alpha * alpha)

/**
 * [color] at [alpha] over [under], as an opaque colour: a RemoteViews image's tint with transparency darkens it (SRC_ATOP)
 * where iOS's `.opacity` lets the background through.
 */
internal fun flatten(
    color: Color,
    alpha: Float,
    under: Color,
): Color {
    val a = color.alpha * alpha
    return Color(
        red = color.red * a + under.red * (1 - a),
        green = color.green * a + under.green * (1 - a),
        blue = color.blue * a + under.blue * (1 - a),
    )
}

package com.mwbm.clearlist.widget

import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.designsystem.SystemColors
import com.mwbm.clearlist.core.featureslogic.SwiftColorHex
import com.mwbm.clearlist.core.featureslogic.WidgetRingColor

/**
 * The widget's colours as WidgetKit draws iOS's, light and dark, measured on the iOS 26.5 simulator from the widget's
 * own views (docs/ios-reference/widget/, `tools/capture_ios_extensions.sh`); a list's colour as iOS's `Color(hex:)`
 * reads it. The widget doesn't follow the app's style, as iOS's doesn't.
 */
internal object WidgetColors {
    /** `.containerBackground(.fill.tertiary, for: .widget)`: #EFEFF0, #1C1C1F. */
    val background: ColorProvider = ColorProvider(day = Color(0xFFEFEFF0), night = Color(0xFF1C1C1F))

    /** `.primary` text. */
    val label: ColorProvider = ColorProvider(day = Color.Black, night = Color.White)

    /** `.secondary` text: the primary at half strength in a widget (#777778 and #8E8E8F on the background). */
    val secondary: ColorProvider = ColorProvider(day = Color(0x80000000), night = Color(0x80FFFFFF))

    /** A disabled button's `.primary` text (a view-only list's rows in the large widget): at half strength too. */
    val disabledLabel: ColorProvider = secondary

    /** A disabled button's `.secondary` text: a quarter (#B3B3B4 and #555557). */
    val disabledSecondary: ColorProvider = ColorProvider(day = Color(0x40000000), night = Color(0x40FFFFFF))

    /** `Divider()`: a pixel of #BBBBBE, #3E3E41. */
    val separator: ColorProvider = ColorProvider(day = Color(0xFFBBBBBE), night = Color(0xFF3E3E41))

    /** The large widget's progress track, `.quaternary`: #8A8A8E, #6C6C70. */
    val track: ColorProvider = ColorProvider(day = Color(0xFF8A8A8E), night = Color(0xFF6C6C70))

    /** A list's colour (iOS `Color(hex:)`, UtilitiesExtensions.swift:54-76). */
    fun accent(hex: String): Color = Color(SwiftColorHex.argb(hex))

    /** The small widget's ring: the list's colour, or SwiftUI's `.orange` / `.red` near and over the budget. */
    fun ring(
        color: WidgetRingColor,
        hex: String,
        darkMode: Boolean,
    ): Color =
        when (color) {
            WidgetRingColor.ACCENT -> accent(hex)
            WidgetRingColor.ORANGE -> SystemColors.of(darkMode).orange
            WidgetRingColor.RED -> SystemColors.of(darkMode).red
        }

    /** [this] colour at [alpha] of its own opacity. */
    fun Color.faded(alpha: Float): Color = copy(alpha = this.alpha * alpha)

    private val backgroundDay = Color(0xFFEFEFF0)
    private val backgroundNight = Color(0xFF1C1C1F)

    /**
     * [color] at [alpha] over the widget's background, as an opaque colour light and dark: an image's tint with
     * transparency darkens it on a home screen (RemoteViews tints with SRC_ATOP) where iOS's `.opacity` lets the
     * background through.
     */
    fun over(
        color: Color,
        alpha: Float,
    ): ColorProvider = ColorProvider(day = blend(color, alpha, backgroundDay), night = blend(color, alpha, backgroundNight))

    /** `.secondary` for an image: the primary at half strength, opaque ([over]). */
    val secondaryImage: ColorProvider =
        ColorProvider(day = blend(Color.Black, 0.5f, backgroundDay), night = blend(Color.White, 0.5f, backgroundNight))

    private fun blend(
        color: Color,
        alpha: Float,
        under: Color,
    ): Color =
        Color(
            red = color.red * alpha + under.red * (1 - alpha),
            green = color.green * alpha + under.green * (1 - alpha),
            blue = color.blue * alpha + under.blue * (1 - alpha),
        )

    /** A fixed colour, the same light and dark. */
    fun fixed(color: Color): ColorProvider = ColorProvider(color)
}

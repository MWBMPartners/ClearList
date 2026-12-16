package com.mwbm.clearlist.core.designsystem.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import kotlin.math.PI

/**
 * The app's springs (iOS `AppTheme.Motion` and the springs its components use). SwiftUI's
 * `spring(response:dampingFraction:)` is a mass-1 spring whose undamped period is `response` seconds, so it
 * becomes a Compose spring with the same damping ratio and stiffness (2π / response)².
 */
public object ClearlistMotion {
    /** Compose stiffness for a SwiftUI spring `response` in seconds. */
    public fun stiffness(response: Double): Float = ((2 * PI / response) * (2 * PI / response)).toFloat()

    /** SwiftUI `.spring(response:dampingFraction:)` as a Compose [SpringSpec]. */
    public fun <T> iosSpring(
        response: Double,
        dampingFraction: Double,
        visibilityThreshold: T? = null,
    ): SpringSpec<T> = spring(dampingRatio = dampingFraction.toFloat(), stiffness = stiffness(response), visibilityThreshold)

    /** General content transitions: cards appearing, layout shifts (UtilitiesTheme.swift:37). */
    public fun <T> standard(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.42, 0.78, visibilityThreshold)

    /** Snappy feedback for taps and toggles (UtilitiesTheme.swift:39). */
    public fun <T> snappy(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.3, 0.72, visibilityThreshold)

    /** A little bounce for celebratory moments (UtilitiesTheme.swift:41). */
    public fun <T> bouncy(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.34, 0.58, visibilityThreshold)

    /** A Lists row sliding in (ViewsHomeView.swift:1197). */
    public fun <T> rowEntrance(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.45, 0.75, visibilityThreshold)

    /** An item added to a list (ViewsListDetailView.swift `insertItem`). */
    public fun <T> itemAdd(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.38, 0.7, visibilityThreshold)

    /** The checkbox's bounce when tapped (ViewsComponentsItemRow.swift:372). */
    public fun <T> checkboxBounce(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.28, 0.45, visibilityThreshold)

    /** The checkbox filling or emptying (ViewsComponentsItemRow.swift:373). */
    public fun <T> checkboxFill(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.3, 0.6, visibilityThreshold)

    /** A quick-add chip ticking (ViewsComponentsQuickAddChips.swift:127). */
    public fun <T> chipTap(visibilityThreshold: T? = null): SpringSpec<T> = iosSpring(0.3, 0.55, visibilityThreshold)
}

/** SwiftUI's timing curves (the CSS cubic Béziers it uses). */
public object ClearlistEasing {
    public val EaseInOut: Easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
    public val EaseOut: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
    public val EaseIn: Easing = CubicBezierEasing(0.42f, 0f, 1f, 1f)
}

/** Timed animations and their scales, in milliseconds (inventory §3.7, §3.9, §3.13). */
public object ClearlistDurations {
    /** The checkbox's bounce (scale [CHECKBOX_BOUNCE_SCALE]) before it settles (ViewsComponentsItemRow.swift:376). */
    public const val CHECKBOX_BOUNCE: Int = 140
    public const val CHECKBOX_BOUNCE_SCALE: Float = 1.2f

    /** Confetti dots travelling out, easeOut (ViewsComponentsItemRow.swift:416), then removed (:264). */
    public const val CONFETTI_TRAVEL: Int = 380
    public const val CONFETTI_REMOVE: Int = 450

    /** A row's checked state fading, easeInOut (ViewsComponentsItemRow.swift:129). */
    public const val ITEM_CHECKED_FADE: Int = 200

    /** A collaborator's change glowing on a row, easeOut after a delay (ViewsComponentsItemRow.swift:134). */
    public const val COLLABORATOR_GLOW: Int = 1000
    public const val COLLABORATOR_GLOW_DELAY: Int = 150

    /** Progress bars and rings, easeInOut (ViewsComponentsStyleKit.swift:401, ViewsComponentsListCard.swift:25). */
    public const val PROGRESS: Int = 350

    /** Picking a style in Settings, easeInOut (ViewsComponentsStyleKit.swift:420). */
    public const val STYLE_PICK: Int = 250

    /** A Lists row pressed (scale [ROW_PRESS_SCALE]), easeInOut (ViewsHomeView.swift:1642-1643). */
    public const val ROW_PRESS: Int = 120
    public const val ROW_PRESS_SCALE: Float = 0.97f

    /** `.tactile` buttons pressed: scale and opacity on the snappy spring (UtilitiesTheme.swift:99-104). */
    public const val TACTILE_PRESS_SCALE: Float = 0.96f
    public const val TACTILE_PRESS_OPACITY: Float = 0.9f

    /** Each Lists row starts this much after the one above, for at most [ROW_ENTRANCE_MAX_STEPS] rows (ViewsHomeView.swift:1176). */
    public const val ROW_ENTRANCE_STAGGER: Int = 55
    public const val ROW_ENTRANCE_MAX_STEPS: Int = 6

    /** The empty Lists screen's emoji bobbing, easeInOut, repeating both ways (ViewsHomeView.swift:1830). */
    public const val EMPTY_HOME_BOB: Int = 1000

    /** The empty list's icon bobbing, easeInOut, repeating both ways (ViewsListDetailView.swift:794). */
    public const val EMPTY_LIST_BOB: Int = 1100

    /** The mic pulsing (scale 1.0 to 1.2) while recording, easeInOut, repeating both ways (ViewsListDetailView.swift:3053). */
    public const val MIC_PULSE: Int = 600

    /** The add bar's leading emoji changing, easeInOut (ViewsListDetailView.swift:3006). */
    public const val ADD_BAR_EMOJI: Int = 150
}

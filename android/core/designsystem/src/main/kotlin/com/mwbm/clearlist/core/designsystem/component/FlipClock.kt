package com.mwbm.clearlist.core.designsystem.component

import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.FlipClockFace
import com.mwbm.clearlist.core.featureslogic.FlipClockMotion
import com.mwbm.clearlist.core.featureslogic.FlipClockUnit
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** The test tag on the countdown, on the flip clock and the pill alike (iOS `accessibilityIdentifier("event-countdown")`). */
internal const val EVENT_COUNTDOWN_TAG: String = "event-countdown"

/**
 * The digit size in sp (iOS `.font(.appNumber(size: 30))`, ViewsFlipClock.swift:90). [AppFont] applies the font scale
 * itself, so this is the unscaled number: the card is sized from `30.sp.toDp()` and must not scale it a second time.
 */
internal const val FLIP_CLOCK_FONT_SP: Float = 30f

/** Test tags on the two halves of a digit card (Android only; the halves are not separate nodes on iOS). */
internal const val FLIP_HALF_TOP_TAG: String = "flip-half-top"
internal const val FLIP_HALF_BOTTOM_TAG: String = "flip-half-bottom"

/** Above this font scale (iOS: the accessibility text sizes, past xxxLarge) the cards won't fit and the pill stands in. */
internal const val FLIP_CLOCK_MAX_FONT_SCALE: Float = 1.5f

/**
 * The split-flap countdown (iOS `FlipClockView`/`FlipClockFaceView`, ViewsFlipClock.swift): days, hours, minutes and
 * seconds on digit cards that flip about their middle, for [face] at [secondsLeft]. Only the cards whose digit changed
 * flip, each keyed by its id ("hours.0"). Reads aloud as one node, "Countdown: 5 hours, 12 minutes, 3 seconds". Always
 * drawn left to right, as digits are. [LiveCountdownPill]'s sibling [LiveFlipClock] ticks it.
 */
@Composable
public fun FlipClock(
    face: FlipClockFace,
    accent: Color,
    secondsLeft: Double,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberReduceMotion(),
) {
    val tokens = ClearlistTheme.tokens
    val ink = FlipClockInk.legible(accent, tokens.colors.surface)
    val motion = FlipClockMotion.resolve(reduceMotion)
    val pulsing = FlipClockMotion.pulses(secondsLeft, reduceMotion)
    val density = LocalDensity.current
    // 30 sp, scaled like the title text style (ViewsFlipClock.swift:90).
    val fontSize = with(density) { 30.sp.toDp() }
    val card = Pair(fontSize * 0.84f, fontSize * 1.18f)
    val spoken = spokenText(face)
    val label = stringResource(R.string.countdown_label, spoken)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier
                .testTag(EVENT_COUNTDOWN_TAG)
                .clearAndSetSemantics { contentDescription = label },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            face.groups.forEachIndexed { index, group ->
                key(group.unit) {
                    if (index > 0) Colon(fontSize, card.second)
                    SecondsPulse(pulsing && group.unit == FlipClockUnit.SECONDS, face.text) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                val digits = face.cards.filter { it.id.startsWith("${group.unit.raw}.") }
                                digits.forEach { digit ->
                                    key(digit.id) { FlipDigitCard(digit.digit, ink, motion, card.first, card.second, FLIP_CLOCK_FONT_SP) }
                                }
                            }
                            BasicText(
                                unitLabel(group.unit),
                                style =
                                    AppFont.app(11f, FontWeight.Medium).copy(
                                        color = tokens.colors.textSecondary,
                                        textAlign = TextAlign.Center,
                                    ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun unitLabel(unit: FlipClockUnit): String {
    val text =
        stringResource(
            when (unit) {
                FlipClockUnit.DAYS -> R.string.flip_clock_days
                FlipClockUnit.HOURS -> R.string.flip_clock_hours
                FlipClockUnit.MINUTES -> R.string.flip_clock_minutes
                FlipClockUnit.SECONDS -> R.string.flip_clock_seconds
            },
        )
    return if (ClearlistTheme.metrics.capitalHeaders) text.uppercase() else text
}

/** "5 hours, 12 minutes, 3 seconds": the units spelled out, so TalkBack doesn't read "05:12:03" as a time of day. */
@Composable
internal fun spokenText(face: FlipClockFace): String {
    val spoken =
        face.groups.map { group ->
            pluralStringResource(
                when (group.unit) {
                    FlipClockUnit.DAYS -> R.plurals.flip_clock_spoken_days
                    FlipClockUnit.HOURS -> R.plurals.flip_clock_spoken_hours
                    FlipClockUnit.MINUTES -> R.plurals.flip_clock_spoken_minutes
                    FlipClockUnit.SECONDS -> R.plurals.flip_clock_spoken_seconds
                },
                group.value,
                group.value,
            )
        }
    return spoken.joinToString(", ")
}

/** The seconds pair swells 1 to 1.06 and settles back each second through the final ten (the fixed iOS keyframes). */
@Composable
private fun SecondsPulse(
    pulsing: Boolean,
    tick: String,
    content: @Composable () -> Unit,
) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(pulsing, tick) {
        if (pulsing) {
            scale.snapTo(1f)
            scale.animateTo(FlipClockMotion.PULSE_SCALE, tween(FlipClockMotion.PULSE_UP_MILLIS))
            scale.animateTo(1f, tween(FlipClockMotion.PULSE_DOWN_MILLIS))
        } else {
            scale.snapTo(1f)
        }
    }
    Box(
        Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    ) { content() }
}

/** Two 3 dp dots in the tertiary text colour, 0.2 of the font size apart, centred on the cards. */
@Composable
private fun Colon(
    fontSize: Dp,
    height: Dp,
) {
    Column(
        Modifier.height(height),
        verticalArrangement = Arrangement.spacedBy(fontSize * 0.2f, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val dot = with(LocalDensity.current) { 3.sp.toDp() }
        repeat(2) { Box(Modifier.size(dot).background(ClearlistTheme.colors.textTertiary, CircleShape)) }
    }
}

/** Ease-in, over the full 180 degrees (iOS `.easeIn(duration: 0.35)`). */
private val FlipEasing = CubicBezierEasing(0.42f, 0f, 1f, 1f)
private val EaseInOut = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

/**
 * One digit. Flips about its middle: the old digit's top half falls over the hinge (0 to -90 degrees about its bottom
 * edge), then the new digit's bottom half lands (90 to 0 about its top edge), all one 0.35 s ease-in. With Reduce
 * Motion the digits cross-fade instead (ViewsFlipClock.swift:134-246).
 */
@Composable
internal fun FlipDigitCard(
    digit: Int,
    ink: Color,
    motion: FlipClockMotion,
    width: Dp,
    height: Dp,
    fontSize: Float,
) {
    if (motion == FlipClockMotion.CROSS_FADE) {
        Crossfade(digit, animationSpec = tween(FlipClockMotion.CROSS_FADE_DURATION_MILLIS, easing = EaseInOut), label = "flip digit") {
            CardFace(it, ink, width, height, fontSize)
        }
        return
    }
    var current by remember { mutableIntStateOf(digit) }
    var previous by remember { mutableIntStateOf(digit) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(digit) {
        if (digit == current) return@LaunchedEffect
        previous = current
        current = digit
        progress.snapTo(0f)
        progress.animateTo(1f, tween(FlipClockMotion.FLIP_DURATION_MILLIS, easing = FlipEasing))
    }
    val p = progress.value
    val heightPx = with(LocalDensity.current) { height.toPx() }
    Box(Modifier.size(width, height)) {
        Half(current, ink, width, height, fontSize, top = true, Modifier.align(Alignment.TopCenter))
        Half(if (p >= 1f) current else previous, ink, width, height, fontSize, top = false, Modifier.align(Alignment.BottomCenter))
        if (p < 1f) {
            val falling = p < 0.5f
            // A slight shadow sweeps across the flap as it turns edge-on (0.28 x sin(pi p)).
            val shade = 0.28f * sin(p * PI.toFloat())
            if (falling) {
                Half(
                    previous,
                    ink,
                    width,
                    height,
                    fontSize,
                    top = true,
                    Modifier
                        .align(Alignment.TopCenter)
                        .graphicsLayer {
                            rotationX = -180f * p
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            cameraDistance = 2f * heightPx
                        },
                    shade,
                )
            } else {
                Half(
                    current,
                    ink,
                    width,
                    height,
                    fontSize,
                    top = false,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .graphicsLayer {
                            rotationX = 180f * (1f - p)
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            cameraDistance = 2f * heightPx
                        },
                    shade,
                )
            }
        }
        // The hinge, in the separator colour (visible in Ledger and Tint, where the card matches the canvas).
        Box(
            Modifier
                .align(Alignment.Center)
                .size(width, 1.dp)
                .background(ClearlistTheme.colors.separator),
        )
    }
}

/** The top or bottom half of the card showing [digit]; bottom halves are 7% darker, [shade] more on a turning flap. */
@Composable
private fun Half(
    digit: Int,
    ink: Color,
    width: Dp,
    height: Dp,
    fontSize: Float,
    top: Boolean,
    modifier: Modifier,
    shade: Float = 0f,
) {
    val darkness = (if (top) 0f else FlipClockInk.BOTTOM_HALF_DARKNESS) + shade
    val heightPx = with(LocalDensity.current) { height.roundToPx() }
    Box(
        modifier
            .size(width, height / 2)
            .clipToBounds()
            .testTag(if (top) FLIP_HALF_TOP_TAG else FLIP_HALF_BOTTOM_TAG),
    ) {
        // The whole card is measured at its own size and placed at 0 (top half) or -h/2 (bottom half) in the half-height
        // box, so each half shows its own half of one digit. (A requiredSize child would be centred, and both halves
        // would draw the middle band.)
        Box(
            Modifier.layout { measurable, constraints ->
                val placeable =
                    measurable.measure(
                        constraints.copy(minWidth = 0, minHeight = 0, maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity),
                    )
                layout(placeable.width, heightPx / 2) { placeable.placeRelative(0, if (top) 0 else -(heightPx - heightPx / 2)) }
            },
        ) {
            CardFace(digit, ink, width, height, fontSize)
            if (darkness > 0f) Box(Modifier.size(width, height).background(Color.Black.copy(alpha = darkness.coerceAtMost(1f))))
        }
    }
}

/** The whole card with [digit]: the theme's surface (Ledger adds a 1 dp separator stroke) and the digit in [ink]. */
@Composable
internal fun CardFace(
    digit: Int,
    ink: Color,
    width: Dp,
    height: Dp,
    fontSize: Float,
) {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(min(tokens.metrics.chipRadius.value, 8f).dp)
    Box(
        Modifier
            .size(width, height)
            .background(tokens.colors.surface, shape)
            .then(if (tokens.style == ClearlistStyle.LEDGER) Modifier.border(1.dp, tokens.colors.separator, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            digit.toString(),
            style = AppFont.appNumber(fontSize, FontWeight.SemiBold).copy(color = ink, textAlign = TextAlign.Center),
            maxLines = 1,
        )
    }
}

/**
 * Whether the person turned animations off (Settings > Accessibility > Remove animations, or the animator duration
 * scale at 0): iOS's Reduce Motion. The clock then cross-fades and never pulses.
 */
@Composable
public fun rememberReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) {
        runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

/**
 * The width [face] needs at [fontSize] (cards, gaps, colons): the clock falls back to the pill when the space is
 * narrower (iOS `ViewThatFits`).
 */
internal fun flipClockWidth(
    face: FlipClockFace,
    fontSize: Dp,
): Dp {
    val card = fontSize * 0.84f
    val dot = fontSize * 0.1f
    val groups = face.groups.sumOf { (it.digits.size * card.value + (it.digits.size - 1) * 3f).toDouble() }.toFloat()
    return (groups + (face.groups.size - 1) * (dot.value + 8f)).dp
}

/** The seconds left to [date] from [now], for [FlipClock]'s pulse. */
internal fun secondsLeft(
    date: Instant,
    now: Instant,
): Double = Duration.between(now, date).toMillis() / 1_000.0

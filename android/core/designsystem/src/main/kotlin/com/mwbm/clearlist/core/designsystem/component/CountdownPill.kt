package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.EventPhase
import com.mwbm.clearlist.core.featureslogic.EventText
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

/**
 * The live countdown to a list's event (iOS `CountdownPill`, ViewsListEventSheet.swift:109-145): a timer and
 * [text] ("2d 14h 05m", "14:05:32") in the list's [accentColor], or a party popper
 * and "It's time!" once [text] is null, on the style's selected [glassPill] (the list's colour at 18%; iOS
 * ViewsListEventSheet.swift:136). Digits roll as they change, as SwiftUI's numeric text does.
 * [LiveCountdownPill] ticks it.
 */
@Composable
public fun CountdownPill(
    text: String?,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val label =
        if (text != null) stringResource(R.string.countdown_label, text) else stringResource(R.string.countdown_reached)
    Row(
        modifier
            .clearAndSetSemantics { contentDescription = label }
            .glassPill(accent = accentColor, selected = true)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(if (text == null) "party.popper.fill" else "timer", 12f, accentColor)
        RollingText(
            text ?: stringResource(R.string.countdown_its_time),
            AppFont.appNumber(14f, FontWeight.SemiBold).copy(color = accentColor),
        )
    }
}

/**
 * [CountdownPill] counting down to [date] with `EventText.liveCountdown`: each minute until the final day, then
 * each second, on the boundaries `EventText.countdownTicks` gives (iOS `CountdownSchedule`,
 * ViewsListEventSheet.swift:83-104). "It's time!" shows for `EventPhase.celebrationWindow`, then the pill goes
 * (iOS `phase != .over`, :121). [clock] is for tests.
 *
 * Platform difference: iOS passes `showsSeconds: context.cadence <= .seconds` and a `.lowFrequency` schedule so an
 * always-on display drops the seconds (:119-120). Android has no always-on cadence for a composable, so seconds show
 * whenever the screen is drawing, which is iOS's `.normal` mode. The confetti and success haptic at zero (:140-142)
 * are not ported here.
 */
@Composable
public fun LiveCountdownPill(
    date: Instant,
    accentColor: Color,
    modifier: Modifier = Modifier,
    clock: () -> Instant = Instant::now,
) {
    val now by produceState(clock(), date) {
        while (true) {
            val current = clock()
            value = current
            val next = EventText.countdownTicks(date, current).drop(1).firstOrNull() ?: break
            delay(Duration.between(clock(), next).toMillis().coerceAtLeast(0))
        }
    }
    if (EventPhase.of(date, now) != EventPhase.OVER) {
        CountdownPill(EventText.liveCountdown(date, now, showsSeconds = true), accentColor, modifier)
    }
}

/** Each character slides up into place when it changes (SwiftUI `.contentTransition(.numericText())`, snappy 0.2 s). */
@Composable
private fun RollingText(
    text: String,
    style: TextStyle,
) {
    val offset: FiniteAnimationSpec<IntOffset> = ClearlistMotion.iosSpring(ROLL_RESPONSE, ROLL_DAMPING)
    val fade: FiniteAnimationSpec<Float> = ClearlistMotion.iosSpring(ROLL_RESPONSE, ROLL_DAMPING)
    Row {
        text.forEachIndexed { index, character ->
            key(index) {
                AnimatedContent(
                    character,
                    transitionSpec = {
                        (slideInVertically(offset) { it } + fadeIn(fade)) togetherWith
                            (slideOutVertically(offset) { -it } + fadeOut(fade)) using SizeTransform(clip = true)
                    },
                    label = "countdown digit",
                ) { BasicText(it.toString(), style = style) }
            }
        }
    }
}

/** SwiftUI `.snappy(duration: 0.2)`: a 0.2 s spring with a little bounce. */
private const val ROLL_RESPONSE = 0.2
private const val ROLL_DAMPING = 0.85

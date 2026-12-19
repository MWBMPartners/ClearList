package com.mwbm.clearlist.widget

import android.content.Context
import android.content.res.Configuration
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextWidgetContent
import com.mwbm.clearlist.core.platform.AppEntry
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetStateKeys
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import com.mwbm.clearlist.widget.theme.resolve
import dagger.hilt.android.EntryPointAccessors
import java.time.Instant
import java.util.Locale
import androidx.glance.appwidget.action.actionStartActivity as startActivity

/**
 * The Now and Next widget (iOS `TripNowNextWidget`, "Now and Next", "Your trip's next plan and when to leave."): the trip's
 * next plan, how long until you must leave or it starts, the journey and, wide enough, the plan after it. A tap opens the
 * plan's day (`clearlist://list?id=&stop=&day=`); with nothing coming up it opens the app.
 *
 * iOS hands WidgetKit a timeline (a slot now and one at each leave-by and start); Android has none, so this widget reads the
 * feed live ([NowNextData], through [WidgetEntryPoint.nowNextFeed]), counts down with a RemoteViews Chronometer that ticks on
 * the home screen by itself, and [NowNextWidgetUpdates] redraws it at each boundary (the words and the next plan change there).
 * The families are small below 250 dp wide and medium from there (iOS's accessoryRectangular is the lock screen's, which
 * Android's launcher doesn't have).
 */
public class TripNowNextWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val graph = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
        val feed = graph.nowNextFeed().data
        val clock = graph.clock()
        val settings = graph.appSettings()
        val initial = graph.nowNextFeed().current()
        provideContent {
            val data by feed.collectAsState(initial)
            val appStyle by settings.flow(AppSetting.APP_STYLE).collectAsState(settings[AppSetting.APP_STYLE])
            val state = currentState<Preferences>()
            // Read on every redraw ([ClearlistWidget.REDRAWN] changes for redraws that are only about time).
            state[ClearlistWidget.REDRAWN]
            val now = clock.instant()
            val look = WidgetStyleResolver.look(WidgetStyleChoice.fromRaw(state[WidgetStateKeys.STYLE]), appStyle.raw)
            NowNextBody(nowNextContent(data, now), now, look)
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        // The picker's preview: iOS's placeholder, a plan an hour on with a 14 minute walk.
        provideContent { NowNextBody(sample(Instant.now()), Instant.now()) }
    }

    public companion object {
        /** iOS's placeholder (TripNowNextWidget.swift:42-47): Tower of London in an hour, leave in 46 minutes. */
        internal fun sample(now: Instant): NowNextWidgetContent {
            val start = now.plusSeconds(3_600)
            return NowNextWidgetContent(
                tripName = "Spring tour",
                tripEmoji = "🧭",
                accentColorHex = "#2DD4BF",
                planId = "00000000-0000-0000-0000-000000000002",
                planName = "Tower of London",
                caption = "Next · Tower of London · 11:00",
                startText = "11:00",
                phase = NowNext.Phase.LeaveIn(start.epochSecond - 840),
                countdownTo = start.minusSeconds(840),
                headline = null,
                journey = "14 min walking",
                then = null,
                link = "clearlist://list?id=00000000-0000-0000-0000-000000000000&stop=00000000-0000-0000-0000-000000000001&day=2026-06-02",
            )
        }
    }
}

/** What the widget shows of [data] at [now], in the device's locale and 12 or 24 hour clock; null when nothing is coming up. */
@Composable
internal fun nowNextContent(
    data: NowNextData,
    now: Instant,
): NowNextWidgetContent? {
    val context = LocalContext.current
    val locale: Locale = context.resources.configuration.locales[0]
    return NowNextWidgetContent.of(data.plans, data.trips, now.epochSecond, locale, DateFormat.is24HourFormat(context))
}

/** The widget's content, which opens the plan's day. */
internal const val NOW_NEXT_TAG: String = "now-next-widget"

/** The caption line, the big line, the journey, the "Then" line and the empty state's two lines. */
internal const val NOW_NEXT_CAPTION_TAG: String = "now-next-caption"
internal const val NOW_NEXT_BIG_TAG: String = "now-next-big"
internal const val NOW_NEXT_JOURNEY_TAG: String = "now-next-journey"
internal const val NOW_NEXT_THEN_TAG: String = "now-next-then"

/** The ticking countdown in the big line. */
internal const val NOW_NEXT_TIMER_TAG: String = "now-next-timer"

/** The widget for [content] (null: the empty state), small below [ClearlistWidget.WIDE] wide and medium from there. */
@Composable
internal fun NowNextBody(
    content: NowNextWidgetContent?,
    now: Instant,
    look: WidgetLook = WidgetLook.NATIVE,
) {
    val medium = LocalSize.current.width >= ClearlistWidget.WIDE
    val skin = rememberSkin(look, content?.accentColorHex ?: NOW_NEXT_EMPTY_HEX)
    WidgetFrame(skin) {
        if (content == null) NowNextEmpty(skin) else NowNextFilled(skin, content, now, medium)
    }
}

/** What the empty widget colours itself with when there's no trip: Indigo, the app's own colour. */
private const val NOW_NEXT_EMPTY_HEX = "#5856D6"

private fun Context.isNight(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

/**
 * The trip's colour as readable text on the widget (iOS `AccentContrast.readable(hex, on: black or white)`): mixed toward
 * black on a light widget and white on a dark one, in 2% steps, until it reaches 3:1.
 */
internal fun readableAccent(
    hex: String,
    dark: Boolean,
): Color = readableAccent(hex, if (dark) Color.Black else Color.White)

/** The trip's colour as text on [background]: the same steps, toward black on a light ground and white on a dark one. */
internal fun readableAccent(
    hex: String,
    background: Color,
): Color =
    Contrast
        .readable(
            Rgb.fromHex(hex),
            Rgb(background.red.toDouble(), background.green.toDouble(), background.blue.toDouble()),
            3.0,
        ).toColor()

/**
 * The big line's colour: Ledger's ink and Tint's white (no list colour is drawn on them), Native's and Material You's trip
 * colour readable on black or white as iOS draws it, Soft's and Compact's readable on their own container.
 */
private fun bigColor(
    skin: WidgetSkin,
    context: Context,
    hex: String,
): Color =
    when (skin.look.style) {
        LookStyle.LEDGER, LookStyle.TINT -> skin.palette.text.resolve(context)
        LookStyle.NATIVE, LookStyle.MATERIAL_YOU -> readableAccent(hex, context.isNight())
        LookStyle.SOFT, LookStyle.COMPACT -> readableAccent(hex, skin.palette.container.resolve(context))
    }

@Composable
private fun NowNextFilled(
    skin: WidgetSkin,
    content: NowNextWidgetContent,
    now: Instant,
    medium: Boolean,
) {
    val context = LocalContext.current
    val accent = bigColor(skin, context, content.accentColorHex)
    val secondary = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(12f))
    Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = NOW_NEXT_TAG }.clickable(openList(context, content.link))) {
        Text(
            "${content.tripEmoji} ${content.caption}",
            style = secondary,
            maxLines = 2,
            modifier = GlanceModifier.semantics { testTag = NOW_NEXT_CAPTION_TAG },
        )
        Spacer(GlanceModifier.height(4.dp))
        BigLine(skin, content, now, accent, stacked = !medium)
        content.journey?.let {
            Spacer(GlanceModifier.height(4.dp))
            Text(it, style = secondary, maxLines = 1, modifier = GlanceModifier.semantics { testTag = NOW_NEXT_JOURNEY_TAG })
        }
        if (medium) {
            content.then?.let {
                Spacer(GlanceModifier.defaultWeight())
                Text(
                    context.getString(R.string.now_next_then, it.planName, it.startText),
                    style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(13f)),
                    maxLines = 1,
                    modifier = GlanceModifier.fillMaxWidth().semantics { testTag = NOW_NEXT_THEN_TAG },
                )
            }
        }
    }
}

/**
 * "Leave in 12:00" / "Starts in 1:05:00" with the time ticking (iOS `Text(phase.words) + Text(timerInterval:)`), or
 * "Time to leave" / "Starting now" alone. 22 pt bold in the trip's colour.
 */
@Composable
private fun BigLine(
    skin: WidgetSkin,
    content: NowNextWidgetContent,
    now: Instant,
    accent: Color,
    stacked: Boolean,
) {
    val context = LocalContext.current
    val style = skin.countStyle(ColorProvider(accent), fixed(22f))
    val until = content.countdownTo
    val words =
        when (content.phase) {
            is NowNext.Phase.LeaveIn -> context.getString(R.string.now_next_leave_in) + " "
            is NowNext.Phase.StartsIn -> context.getString(R.string.now_next_starts_in) + " "
            else -> null
        }
    val timer = until?.let { timerViews(context, it, now, accent, sizeDp = 22f, layout = R.layout.widget_now_next_timer) }
    val tag = GlanceModifier.semantics { testTag = NOW_NEXT_BIG_TAG }
    if (words == null || timer == null) {
        Text(content.headline.orEmpty(), style = style, maxLines = 1, modifier = tag)
        return
    }
    val ticking = GlanceModifier.semantics { testTag = NOW_NEXT_TIMER_TAG }
    if (stacked) {
        // 138 dp holds "Leave in 45:59" only squeezed; iOS scales it down to 70%, here the time takes a line of its own.
        Column(modifier = tag) {
            Text(words, style = style, maxLines = 1)
            AndroidRemoteViews(timer, ticking)
        }
    } else {
        Row(modifier = tag, verticalAlignment = Alignment.CenterVertically) {
            Text(words, style = style, maxLines = 1)
            AndroidRemoteViews(timer, ticking)
        }
    }
}

/** Nothing coming up (iOS's empty state): the two lines, opening the app. */
@Composable
private fun NowNextEmpty(skin: WidgetSkin) {
    val context = LocalContext.current
    val open = startActivity(AppEntry.launchIntent(context) ?: android.content.Intent())
    Column(modifier = GlanceModifier.fillMaxSize().semantics { testTag = NOW_NEXT_TAG }.clickable(open)) {
        Text(
            context.getString(R.string.now_next_empty),
            style = TextStyle(color = skin.palette.text, fontSize = fixed(17f), fontWeight = FontWeight.Bold),
            maxLines = 2,
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            context.getString(R.string.now_next_empty_caption),
            style = TextStyle(color = skin.palette.textSecondary, fontSize = fixed(12f)),
        )
    }
}

/** The widget's receiver: Android delivers its updates and deletions here. */
public class TripNowNextWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TripNowNextWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        // The first one placed: draw at once and plan the next boundary.
        NowNextWidgetUpdates.redrawSoon(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        NowNextWidgetUpdates.cancel(context)
    }
}

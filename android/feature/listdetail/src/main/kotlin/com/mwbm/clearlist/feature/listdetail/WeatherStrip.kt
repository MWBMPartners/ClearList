package com.mwbm.clearlist.feature.listdetail

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.RainInk
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberReduceMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.TemperatureText
import com.mwbm.clearlist.core.featureslogic.WeatherConditions
import com.mwbm.clearlist.core.featureslogic.WeatherSheetText
import com.mwbm.clearlist.core.featureslogic.WeatherStripContent
import com.mwbm.clearlist.core.featureslogic.WeatherText
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherHour
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/*
 * The list header's weather (holiday plan M4, docs/plans/designs/M4-places-weather.md §4.4; iOS ViewsWeatherStrip.swift):
 * a strip of day chips under the event card, Apple's attribution under it, and a sheet for one day's hours. The strip is
 * quiet: while loading, signed out, unconfigured, rate limited, offline without a cache or without Apple's mark, nothing
 * shows at all.
 */

/**
 * The strip (iOS `WeatherStrip`, :15-75): [WeatherStripContent.days] of [ui]'s forecast, shown only with Apple's mark
 * for this appearance. The load runs from a zero-height element that is always here, so it runs while the strip is
 * hidden, and again when the appearance changes ([dark]), which brings the other mark. The fade-in is skipped under
 * Reduce Motion.
 */
@Composable
public fun WeatherStrip(
    ui: WeatherUi,
    accent: Color,
    dark: Boolean,
    load: suspend (com.mwbm.clearlist.core.featureslogic.WeatherRequest, Boolean) -> Unit,
    openLink: (String) -> Unit,
    /** The phone's zone and the moment, for "Updated 14:05" (the day it was fetched is the phone's). */
    deviceZone: ZoneId = ZoneId.systemDefault(),
    now: Instant = Instant.now(),
    onSelect: (WeatherDay) -> Unit,
) {
    val forecast = ui.forecast
    val days = WeatherStripContent.days(forecast, ui.mark(dark) != null, ui.today)
    val reduceMotion = rememberReduceMotion()
    val latestLoad by rememberUpdatedState(load)
    Column {
        Box(Modifier.height(0.dp))
        LaunchedEffect(ui.request, dark) { latestLoad(ui.request, dark) }
        AnimatedVisibility(
            visible = days != null && forecast != null,
            enter = if (reduceMotion) fadeIn(tween(0)) else fadeIn(tween(STRIP_FADE_MILLIS)),
            exit = if (reduceMotion) fadeOut(tween(0)) else fadeOut(tween(STRIP_FADE_MILLIS)),
        ) {
            // Kept while it fades out.
            val shown = remember(days) { days.orEmpty() }
            val locale = LocalConfiguration.current.locales[0]
            // ", updated 14:05" when the forecast is no longer fresh (iOS `WeatherText.updatedSpoken`, M9b T7a).
            val label =
                stringResource(R.string.weather_strip_label, ui.placeName) +
                    (ui.updated?.let { WeatherText.updatedSpoken(it, now, deviceZone, locale) } ?: "")
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier
                        .testTag("weather-strip")
                        .semantics { contentDescription = label }
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    shown.forEach { day -> WeatherChip(day, ui.fahrenheit, accent) { onSelect(day) } }
                }
                forecast?.let { WeatherAttributionRow(it.attribution, ui.mark(dark), openLink) }
                ui.updated?.let { updated ->
                    BasicText(
                        WeatherText.updated(updated, now, deviceZone, locale),
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("weather-updated"),
                        style = AppFont.app(UPDATED_SIZE).copy(color = ClearlistTheme.colors.textTertiary),
                    )
                }
            }
        }
    }
}

/** A chip's symbol colour: iOS draws the symbols multicolor (a yellow sun, grey clouds, blue rain). */
@Composable
private fun symbolTint(symbol: String): Color {
    val system = ClearlistTheme.tokens.system
    return when {
        symbol.startsWith("thermometer.snowflake") || symbol.startsWith("wind") -> system.teal
        symbol.contains("bolt") || symbol.contains("rain") || symbol.contains("drizzle") -> system.blue
        symbol.contains("snow") || symbol.contains("sleet") || symbol.contains("hail") -> system.teal
        symbol.startsWith("moon") -> system.yellow
        symbol.startsWith("thermometer.sun") -> system.orange
        symbol.startsWith("sun") || symbol == "cloud.sun.fill" -> system.yellow
        else -> system.gray
    }
}

/**
 * One day (iOS `WeatherChip`, :79-134): the day ("Sat 21"), its condition's symbol, "high / low", the chance of rain
 * from 10% (an unseen line keeps the chips level) and, on a typical day, a "Typical" badge, on the list's colour at 10%.
 * Read as one button (`weather-day-<date>`) in [WeatherText.dayLabel]'s words. Sizes follow the font scale.
 */
@Composable
internal fun WeatherChip(
    day: WeatherDay,
    fahrenheit: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val system = ClearlistTheme.tokens.system
    val locale = LocalConfiguration.current.locales[0]
    val longPattern = remember(locale) { DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM") }
    val shortPattern = remember(locale) { DateFormat.getBestDateTimePattern(locale, "EEEd") }
    val label = WeatherText.dayLabel(day, fahrenheit, locale, longPattern)
    val hint = stringResource(R.string.weather_day_hint)
    val symbol = WeatherConditions.symbol(day.condition)
    val density = LocalDensity.current
    val minWidth = with(density) { 64.sp.toDp() }
    val symbolBox = with(density) { (22 * 1.3f).sp.toDp() }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .widthIn(min = minWidth + 16.dp)
            .background(accent.copy(alpha = 0.10f), shape)
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onClick)
            .clearAndSetSemantics {
                testTag = "weather-day-${day.date}"
                contentDescription = label
                role = Role.Button
                onClick(hint) {
                    onClick()
                    true
                }
            }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(
            WeatherText.shortDay(day.date, locale, shortPattern),
            style = AppFont.app(12f, FontWeight.SemiBold).copy(color = colors.textSecondary),
        )
        Box(Modifier.height(symbolBox), contentAlignment = Alignment.Center) { Symbol(symbol, 22f, symbolTint(symbol)) }
        BasicText(
            stringResource(
                R.string.weather_temperatures,
                TemperatureText.degrees(day.highC, fahrenheit, locale),
                TemperatureText.degrees(day.lowC, fahrenheit, locale),
            ),
            style = AppFont.appNumber(13f, FontWeight.SemiBold).copy(color = colors.text),
            maxLines = 1,
        )
        if (WeatherText.showsRain(day.precipChance)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                val rain = RainInk.color(ClearlistTheme.tokens.darkMode)
                Symbol(WeatherConditions.RAIN_SYMBOL, 9f, rain)
                BasicText(
                    stringResource(R.string.weather_rain_percent, day.precipChance),
                    style = AppFont.app(11f).copy(color = rain),
                )
            }
        } else {
            // Keeps the chips level.
            BasicText(" ", Modifier.alpha(0f), style = AppFont.app(11f))
        }
        if (day.isTypical) {
            BasicText(
                stringResource(R.string.weather_typical),
                Modifier
                    .background(system.fill, RoundedCornerShape(percent = 50))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                style = AppFont.app(12f, FontWeight.Medium).copy(color = colors.textSecondary),
            )
        }
    }
}

/**
 * Apple's Weather mark and the "Other data sources" link (their attribution rules; iOS `WeatherAttributionRow`,
 * :138-170): the mark [markBytes] for this appearance, else the service's name, then the underlined link, read as one
 * link, "Apple Weather. Other data sources" (`weather-attribution`). Wherever Apple's weather shows: the strip, a day's sheet and
 * the stop agenda.
 */
@Composable
public fun WeatherAttributionRow(
    attribution: WeatherAttribution,
    markBytes: ByteArray?,
    openLink: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val mark = remember(markBytes) { markBytes?.let(WeatherMarkImage::image) }
    val label = stringResource(R.string.weather_attribution_label, attribution.serviceName)
    // A link, as iOS's `.isLink` (Compose has no link role): the action is announced as what it opens.
    val linkLabel = stringResource(R.string.weather_other_sources)
    val textStyle = AppFont.app(11f).copy(color = colors.textSecondary)
    val markHeight = with(LocalDensity.current) { 14.sp.toDp() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clickable(role = Role.Button, onClickLabel = linkLabel) { openLink(attribution.legalUrl) }
            .clearAndSetSemantics {
                testTag = "weather-attribution"
                contentDescription = label
                role = Role.Button
                onClick(linkLabel) {
                    openLink(attribution.legalUrl)
                    true
                }
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mark != null) {
            Image(mark, contentDescription = null, Modifier.height(markHeight), contentScale = ContentScale.Fit)
        } else {
            BasicText(attribution.serviceName, style = textStyle)
        }
        BasicText(
            stringResource(R.string.weather_other_sources),
            style = textStyle.copy(textDecoration = TextDecoration.Underline),
        )
    }
}

/** A cached PNG as an image (iOS `WeatherMarkImage`, :183-190); null for bytes that aren't one. */
internal object WeatherMarkImage {
    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun image(data: ByteArray): ImageBitmap? {
        if (data.size < signature.size || !signature.indices.all { data[it] == signature[it] }) return null
        return BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
    }
}

/**
 * One day (iOS `WeatherDaySheet`, :194-300) at the medium and large detents: the date as the title with Done, the day's
 * header, its hours (forecast days only) and the attribution. A forecast day with hours loads them with [hours]; a
 * typical day has no Hourly section and says where its numbers come from. `weather-day-sheet`.
 */
@Composable
public fun WeatherDaySheet(
    day: WeatherDay,
    ui: WeatherUi,
    dark: Boolean,
    hours: suspend (com.mwbm.clearlist.core.featureslogic.WeatherRequest, String) -> List<WeatherHour>?,
    openLink: (String) -> Unit,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val longPattern = remember(locale) { DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM") }
    val zone = EventPlace.zone(ui.forecast?.tz ?: ui.request.timeZoneId, ui.request.zone)
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    // The hours come from the store; a typical day, or a forecast day without any, has none to ask for.
    val loaded by produceState<HoursLoad>(HoursLoad.Loading, day.date, ui.request) {
        value =
            if (day.isTypical || day.hours != true) {
                HoursLoad.Done(null)
            } else {
                HoursLoad.Done(hours(ui.request, day.date))
            }
    }
    val title = WeatherText.longDate(day.date, locale, longPattern)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().testTag("weather-day-sheet").semantics { paneTitle = title }) {
            SheetBar(title, height = FORM_BAR_HEIGHT, centre = FORM_BAR_CENTRE, trailing = {
                SheetButton(stringResource(R.string.list_done), appText(17f, colors.text, FontWeight.SemiBold)) { close() }
            })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                val sections =
                    buildList {
                        add(FormSection(null, listOf { position -> DayHeader(position, day, ui.fahrenheit, locale) }))
                        if (!day.isTypical) add(hourlySection(loaded, zone, ui.fahrenheit, locale, use24Hour))
                        ui.forecast?.attribution?.let { attribution ->
                            add(
                                FormSection(
                                    null,
                                    listOf { position ->
                                        FormRow(position) { WeatherAttributionRow(attribution, ui.mark(dark), openLink) }
                                    },
                                ),
                            )
                        }
                    }
                FormSections(sections)
                Spacer(Modifier.height(32.dp))
                val inPlace = LocalSheetsInPlace.current
                if (inPlace != null) {
                    Spacer(Modifier.height(inPlace.bottomInset))
                } else {
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
            }
        }
    }
}

private sealed interface HoursLoad {
    data object Loading : HoursLoad

    data class Done(
        val hours: List<WeatherHour>?,
    ) : HoursLoad
}

/** The day's symbol (44), condition (title3 semibold), "High 18° · Low 11°", the chance of rain, and a typical day's note. */
@Composable
private fun DayHeader(
    position: FormRowPosition,
    day: WeatherDay,
    fahrenheit: Boolean,
    locale: Locale,
) {
    val colors = ClearlistTheme.colors
    val symbol = WeatherConditions.symbol(day.condition)
    FormRow(position, Modifier.semantics(mergeDescendants = true) {}, vertical = 16.dp) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Symbol(symbol, 44f, symbolTint(symbol))
            BasicText(
                WeatherConditions.name(day.condition),
                style = AppFont.app(AppTextStyle.TITLE3, FontWeight.SemiBold).copy(color = colors.text),
            )
            BasicText(WeatherSheetText.highLow(day, fahrenheit, locale), style = formBody(colors.text))
            if (WeatherText.showsRain(day.precipChance)) {
                BasicText(
                    stringResource(R.string.weather_rain_chance, stringResource(R.string.weather_rain_percent, day.precipChance)),
                    style = formBody(RainInk.color(ClearlistTheme.tokens.darkMode)),
                )
            }
            if (day.isTypical) {
                val samples = day.samples ?: DEFAULT_SAMPLES
                BasicText(
                    typicalDetail(LocalContext.current.resources, samples),
                    style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()).copy(textAlign = TextAlign.Center),
                )
            }
        }
    }
}

/** The "Hourly" section: the hours, "Hourly forecast isn't available for this day yet." or a progress ring while loading. */
@Composable
private fun hourlySection(
    loaded: HoursLoad,
    zone: java.time.ZoneId,
    fahrenheit: Boolean,
    locale: Locale,
    use24Hour: Boolean,
): FormSection {
    val colors = ClearlistTheme.colors
    val hours = (loaded as? HoursLoad.Done)?.hours
    val rows: List<@Composable (FormRowPosition) -> Unit> =
        when {
            !hours.isNullOrEmpty() -> hours.map { hour -> { position -> HourRow(position, hour, zone, fahrenheit, locale, use24Hour) } }
            loaded is HoursLoad.Done ->
                listOf { position ->
                    FormRow(position, Modifier.testTag("weather-hours-unavailable")) {
                        BasicText(stringResource(R.string.weather_hourly_unavailable), style = formBody(formSecondaryText()))
                    }
                }
            else ->
                listOf { position ->
                    FormRow(position) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.heightIn(max = 24.dp), color = colors.accent, strokeWidth = 2.dp)
                        }
                    }
                }
        }
    return FormSection(stringResource(R.string.weather_hourly), rows)
}

/** One hour (iOS :272-289): the time, the symbol (its night one after dark), the chance of rain from 10%, the temperature. */
@Composable
private fun HourRow(
    position: FormRowPosition,
    hour: WeatherHour,
    zone: java.time.ZoneId,
    fahrenheit: Boolean,
    locale: Locale,
    use24Hour: Boolean,
) {
    val colors = ClearlistTheme.colors
    val symbol = WeatherConditions.symbol(hour.condition, hour.night)
    val label = WeatherSheetText.hourLabel(hour, zone, fahrenheit, locale, use24Hour)
    val style = formTextStyle(AppTextStyle.SUBHEADLINE, colors.text)
    FormRow(
        position,
        Modifier.clearAndSetSemantics {
            testTag = "weather-hour-${WeatherText.hourId(hour.time, zone)}"
            contentDescription = label
        },
    ) {
        BasicText(WeatherText.hour(hour.time, zone, locale, use24Hour), style = style, maxLines = 1)
        Spacer(Modifier.padding(start = 12.dp))
        Symbol(symbol, 15f, symbolTint(symbol))
        Spacer(Modifier.weight(1f))
        if (WeatherText.showsRain(hour.precipChance)) {
            BasicText(
                stringResource(R.string.weather_rain_percent, hour.precipChance),
                style = formTextStyle(AppTextStyle.FOOTNOTE, RainInk.color(ClearlistTheme.tokens.darkMode)),
            )
            Spacer(Modifier.padding(start = 12.dp))
        }
        BasicText(TemperatureText.degrees(hour.tempC, fahrenheit, locale), style = style, maxLines = 1)
    }
}

private const val STRIP_FADE_MILLIS = 250

/** "Updated 14:05" is 13 pt, scaled with the font like the rest (iOS `.font(.app(size: 13))`, scaled since 4aa069f5). */
private const val UPDATED_SIZE = 13f
private const val DEFAULT_SAMPLES = 3

/** What a typical day says of its basis: one sample is "last year", more are "the last N years" (iOS `WeatherSheetText.typicalDetail`). */
internal fun typicalDetail(
    resources: Resources,
    samples: Int,
): String =
    if (samples == 1) {
        resources.getString(R.string.weather_typical_detail_one_year)
    } else {
        resources.getQuantityString(R.plurals.weather_typical_detail, samples, samples)
    }

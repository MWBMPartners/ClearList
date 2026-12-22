package com.mwbm.clearlist.feature.itemdetail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.EventPlaceLink
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openLink
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Currency
import java.util.Locale

/** Test tags of the Details section. */
internal object DetailTags {
    const val SECTION = "details-section"
    const val ADD = "details-add"
    const val SHOW_ALL = "details-show-all"

    fun part(part: String): String = "details-$part"
}

/** One entry as drawn. */
private data class Line(
    val part: String,
    val label: String,
    val value: String,
    /** How far off a date is, or a link's source. */
    val note: String? = null,
    /** How well it is known, when the person didn't set it. */
    val mark: Int? = null,
    /** A tick or a cross. */
    val symbol: String? = null,
    val open: Pair<Int, (Context) -> Unit>? = null,
    val editable: Boolean = true,
)

/**
 * The Details section of an item's page (ARCHITECTURE A12), the same code for every item: only what the item holds, in
 * [ItemDetailsLayout]'s order, two short values to a row where the text is its usual size, and "Add Detail" for one that
 * can be edited. [save] keeps an editor's draft and answers whether it could.
 */
@Composable
internal fun ItemFactsSection(
    item: ListItem,
    names: List<String>,
    currency: String,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    save: (DetailDraft) -> Boolean,
    change: (String, DetailChange) -> Unit,
    today: LocalDate = LocalDate.now(),
) {
    val reading = remember(item.factsJson) { ItemFacts.read(item.factsJson) }
    val newer = reading == ItemFacts.Reading.Newer
    val facts = (reading as? ItemFacts.Reading.Facts)?.facts ?: ItemFacts()
    val entries =
        remember(facts, today, item.link) { ItemDetailsLayout.entries(facts, today.toString(), item.link) }
    if (readOnly && entries.isEmpty() && !newer) return

    var showAll by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<DetailDraft?>(null) }
    val columns = if (LocalDensity.current.fontScale > LARGE_TEXT) 1 else 2
    val title = stringResource(R.string.details_section)
    val colors = ClearlistTheme.colors

    Column(Modifier.fillMaxWidth().testTag(DetailTags.SECTION)) {
        if (entries.isNotEmpty() || newer) StyleSectionTitle(title, Modifier.semantics { heading() })
        Column(Modifier.fillMaxWidth().styledCard().padding(vertical = 4.dp)) {
            if (newer) {
                BasicText(
                    stringResource(R.string.details_newer),
                    Modifier.fillMaxWidth().padding(16.dp),
                    style = AppFont.app(15f).copy(color = colors.textSecondary),
                )
            }
            val shown = if (showAll) entries else entries.take(ItemDetailsLayout.SHOWN)
            ItemDetailsLayout.rows(shown, columns).forEachIndexed { index, row ->
                if (index > 0) Divider()
                Row(Modifier.fillMaxWidth()) {
                    for (entry in row) {
                        val line = line(entry.part, facts, locale, today) ?: continue
                        Entry(line, accent, readOnly, Modifier.weight(1f)) {
                            editing = draftFor(entry.part, facts, currency, locale)
                        }
                    }
                }
            }
            if (entries.size > ItemDetailsLayout.SHOWN) {
                Divider()
                Action(
                    stringResource(if (showAll) R.string.details_show_fewer else R.string.details_show_all),
                    if (showAll) "chevron.up" else "chevron.down",
                    accent,
                    DetailTags.SHOW_ALL,
                ) { showAll = !showAll }
            }
            if (!readOnly && !newer) {
                if (entries.isNotEmpty()) Divider()
                Action(stringResource(R.string.details_add), "plus", accent, DetailTags.ADD) {
                    editing = DetailDraft(currency = currency)
                }
            }
        }
    }
    editing?.let { draft ->
        DetailEditor(
            draft = draft,
            names = names,
            basis = draft.part?.let { basisOf(facts, it) },
            accent = accent,
            locale = locale,
            save = save,
            change = change,
            onDismiss = { editing = null },
        )
    }
}

private const val LARGE_TEXT = 1.3f

/** True when the person didn't set this part, so "This is right" means something. */
private fun basisOf(
    facts: ItemFacts,
    part: String,
): Boolean {
    val id = part.substringAfter(':')
    val basis =
        when (part.substringBefore(':')) {
            "fields" -> facts.fields.firstOrNull { it.id == id }?.basis
            "dates" -> facts.dates.firstOrNull { it.id == id }?.basis
            "places" -> facts.places.firstOrNull { it.id == id }?.basis
            "status" -> facts.status?.basis
            else -> return false
        }
    return basis != ItemFacts.Basis.YOU
}

/** The mark on a value the person didn't set: never by colour alone. */
private fun mark(basis: ItemFacts.Basis?): Int? =
    when (basis) {
        ItemFacts.Basis.YOU -> null
        ItemFacts.Basis.PRINTED, ItemFacts.Basis.CHECKED -> R.string.details_mark_read
        ItemFacts.Basis.SEEN -> R.string.details_mark_seen
        ItemFacts.Basis.GUESSED, null -> R.string.details_mark_guess
    }

@Composable
private fun line(
    part: String,
    facts: ItemFacts,
    locale: Locale,
    today: LocalDate,
): Line? {
    val id = part.substringAfter(':')
    return when (part.substringBefore(':')) {
        "type" -> Line(part, stringResource(R.string.details_type), facts.type.orEmpty())
        "summary" -> Line(part, stringResource(R.string.details_summary), facts.summary.orEmpty())
        "status" ->
            facts.status?.let {
                Line(part, stringResource(R.string.details_status), stringResource(statusName(it.value)), mark = mark(it.basis))
            }
        "fields" -> facts.fields.firstOrNull { it.id == id }?.let { fieldLine(part, it, locale, today) }
        "dates" ->
            facts.dates.firstOrNull { it.id == id }?.let {
                Line(
                    part,
                    stringResource(roleName(it.role)),
                    dateText(it.date, locale),
                    note = howFar(it.date, today),
                    mark = mark(it.basis),
                )
            }
        "places" ->
            facts.places.firstOrNull { it.id == id }?.let { place ->
                val words = listOfNotNull(place.name, place.address).joinToString(", ")
                val label =
                    if (place.role == ItemFacts.PlaceRole.TAKEN) R.string.details_place_taken else R.string.details_place
                val target =
                    if (place.lat != null && place.lon != null) "${place.lat},${place.lon}" else words
                Line(
                    part,
                    stringResource(label),
                    words.ifEmpty { target },
                    mark = mark(place.basis),
                    open = R.string.details_open_map to { context -> context.openMap(target) },
                )
            }
        "links" ->
            facts.links.firstOrNull { it.id == id }?.let { link ->
                Line(
                    part,
                    stringResource(R.string.details_link),
                    ItemFacts.host(link.url) ?: link.url,
                    note = if (link.from == ItemFacts.LinkOrigin.CODE) stringResource(R.string.details_mark_code) else null,
                    open = R.string.details_open_link to { context -> context.openAddress(link.url) },
                )
            }
        else -> null
    }
}

@Composable
private fun fieldLine(
    part: String,
    field: ItemFacts.Field,
    locale: Locale,
    today: LocalDate,
): Line {
    val line = Line(part, field.label, "", mark = mark(field.basis))
    return when (val value = field.value) {
        is ItemFacts.Value.Text -> line.copy(value = value.text)
        is ItemFacts.Value.Choice -> line.copy(value = value.text)
        is ItemFacts.Value.Place ->
            line.copy(value = value.text, open = R.string.details_open_map to { context -> context.openMap(value.text) })
        is ItemFacts.Value.Number -> line.copy(value = listOfNotNull(numberText(value.number, locale), value.unit).joinToString(" "))
        is ItemFacts.Value.Money -> {
            val amount = moneyText(value.minor, value.currency, locale)
            line.copy(value = value.per?.let { stringResource(R.string.details_per, amount, it) } ?: amount)
        }
        is ItemFacts.Value.Flag ->
            line.copy(
                value = stringResource(if (value.flag) R.string.details_yes else R.string.details_no),
                symbol = if (value.flag) "checkmark.circle.fill" else "xmark.circle",
            )
        is ItemFacts.Value.Date -> line.copy(value = dateText(value.date, locale), note = howFar(value.date, today))
        is ItemFacts.Value.Link ->
            line.copy(
                value = ItemFacts.host(value.url) ?: value.url,
                open = R.string.details_open_link to { context -> context.openAddress(value.url) },
            )
        // A kind of value from another version: its own words, which can't be edited.
        null -> line.copy(value = field.said.orEmpty(), editable = false)
    }
}

@Composable
private fun Entry(
    line: Line,
    accent: Color,
    readOnly: Boolean,
    modifier: Modifier,
    onEdit: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val editLabel = stringResource(R.string.details_edit)
    Row(modifier.heightIn(min = MinTouch), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .testTag(DetailTags.part(line.part))
                .then(
                    if (!readOnly && line.editable) {
                        Modifier.clickable(role = Role.Button, onClickLabel = editLabel, onClick = onEdit)
                    } else {
                        Modifier
                    },
                ).semantics(mergeDescendants = true) {}
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(line.label, style = AppFont.app(13f).copy(color = colors.textSecondary))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                line.symbol?.let { Symbol(it, 15f, accent) }
                BasicText(line.value, style = AppFont.app(16f).copy(color = colors.text))
            }
            line.note?.let { BasicText(it, style = AppFont.app(13f).copy(color = colors.textSecondary)) }
            line.mark?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Symbol("sparkles", 11f, colors.textSecondary)
                    BasicText(stringResource(it), style = AppFont.app(12f).copy(color = colors.textSecondary))
                }
            }
        }
        line.open?.let { (label, open) ->
            val words = stringResource(label)
            Row(
                Modifier
                    .size(MinTouch)
                    .clickable(role = Role.Button) { open(context) }
                    .semantics { contentDescription = words },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) { Symbol(if (label == R.string.details_open_map) "map" else "arrow.up.right.square", 17f, accent) }
        }
    }
}

@Composable
private fun Action(
    words: String,
    symbol: String,
    accent: Color,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = MinTouch)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 15f, accent)
        BasicText(words, style = AppFont.app(16f).copy(color = accent))
    }
}

internal fun statusName(status: ItemFacts.Status): Int =
    when (status) {
        ItemFacts.Status.SAVED -> R.string.details_status_saved
        ItemFacts.Status.TODO -> R.string.details_status_todo
        ItemFacts.Status.CONFIRMED -> R.string.details_status_confirmed
        ItemFacts.Status.DONE -> R.string.details_status_done
        ItemFacts.Status.CANCELLED -> R.string.details_status_cancelled
    }

internal fun roleName(role: ItemFacts.DateRole?): Int =
    when (role) {
        ItemFacts.DateRole.STARTS -> R.string.details_role_starts
        ItemFacts.DateRole.ENDS -> R.string.details_role_ends
        ItemFacts.DateRole.BOOK_BY -> R.string.details_role_book_by
        ItemFacts.DateRole.CANCEL_BY -> R.string.details_role_cancel_by
        ItemFacts.DateRole.EXPIRES -> R.string.details_role_expires
        ItemFacts.DateRole.DELIVERY -> R.string.details_role_delivery
        ItemFacts.DateRole.RENEWS -> R.string.details_role_renews
        ItemFacts.DateRole.SERVICE_DUE -> R.string.details_role_service_due
        ItemFacts.DateRole.ISSUED -> R.string.details_role_issued
        ItemFacts.DateRole.MADE -> R.string.details_role_made
        ItemFacts.DateRole.PAST -> R.string.details_role_past
        ItemFacts.DateRole.UNKNOWN, null -> R.string.details_role_date
    }

private fun moneyText(
    minor: Long,
    currency: String,
    locale: Locale,
): String {
    val digits = MinorUnits.exponent(currency)
    val amount = BigDecimal.valueOf(minor).movePointLeft(digits)
    val known = runCatching { Currency.getInstance(currency) }.getOrNull() ?: return "${amount.toPlainString()} $currency"
    return NumberFormat
        .getCurrencyInstance(locale)
        .apply {
            this.currency = known
            minimumFractionDigits = digits
            maximumFractionDigits = digits
        }.format(amount)
}

private fun numberText(
    number: String,
    locale: Locale,
): String =
    number.toBigDecimalOrNull()?.let {
        NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = MAX_DECIMALS }.format(it)
    } ?: number

private const val MAX_DECIMALS = 6

/** As exact as it was written: a time, a day, a day with no year, a month or a year. */
private fun momentText(
    moment: ItemFacts.Moment,
    locale: Locale,
): String {
    val year = moment.year
    val month = moment.month
    val day = moment.day
    val minute = moment.minute

    fun pattern(skeleton: String) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    return when {
        month == null -> year?.toString().orEmpty()
        day == null -> pattern("MMMMy").format(LocalDate.of(year ?: LEAP_YEAR, month, 1))
        year == null -> pattern("dMMMM").format(LocalDate.of(LEAP_YEAR, month, day))
        minute == null -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(LocalDate.of(year, month, day))
        else ->
            DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale)
                .format(LocalDateTime.of(year, month, day, minute / MINUTES, minute % MINUTES))
    }
}

private const val LEAP_YEAR = 2000
private const val MINUTES = 60

@Composable
private fun dateText(
    date: ItemFacts.When,
    locale: Locale,
): String {
    val shown = ItemFacts.shown(date) ?: return date.start
    val start = momentText(shown.start, locale)
    val range = shown.end?.let { stringResource(R.string.details_range, start, momentText(it, locale)) } ?: start
    return listOfNotNull(range, shown.zone).joinToString(" · ")
}

/** "In 3 days", for a date whose day is known. */
@Composable
private fun howFar(
    date: ItemFacts.When,
    today: LocalDate,
): String? {
    val first = date.first ?: return null
    val year = first.year ?: return null
    val month = first.month ?: return null
    val day = first.day ?: return null
    val days = ChronoUnit.DAYS.between(today, LocalDate.of(year, month, day)).toInt()
    return when {
        days == 0 -> stringResource(R.string.details_today)
        days == 1 -> stringResource(R.string.details_tomorrow)
        days == -1 -> stringResource(R.string.details_yesterday)
        days > 0 -> pluralStringResource(R.plurals.details_in_days, days, days)
        else -> pluralStringResource(R.plurals.details_days_ago, -days, -days)
    }
}

/** The maps app answers `geo:`; a browser when none does. */
private fun Context.openMap(text: String) {
    val geo = EventPlaceLink.geoUri(text) ?: return
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geo)))
    } catch (_: ActivityNotFoundException) {
        openLink(EventPlaceLink.webUri(text))
    }
}

/** Only https opens in the app's tab; a plain http address is handed to the browser. */
private fun Context.openAddress(url: String) {
    if (openLink(url) || ItemFacts.host(url) == null) return
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        // No browser: nothing to open it with.
    }
}

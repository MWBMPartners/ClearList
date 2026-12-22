package com.mwbm.clearlist.feature.itemdetail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.ReadingOffers
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.detailDate
import com.mwbm.clearlist.core.designsystem.component.detailHowFar
import com.mwbm.clearlist.core.designsystem.component.detailMark
import com.mwbm.clearlist.core.designsystem.component.detailMeaning
import com.mwbm.clearlist.core.designsystem.component.detailRole
import com.mwbm.clearlist.core.designsystem.component.detailStatus
import com.mwbm.clearlist.core.designsystem.component.detailValue
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CivilDate
import com.mwbm.clearlist.core.featureslogic.EventPlaceLink
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.openLink
import java.time.LocalDate
import java.util.Locale
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** Test tags of the Details section. */
internal object DetailTags {
    const val SECTION = "details-section"
    const val ADD = "details-add"
    const val SHOW_ALL = "details-show-all"
    const val UNDO = "details-undo"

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
    names: List<ItemDetailsLayout.Label>,
    currency: String,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    save: (DetailDraft) -> Boolean,
    change: (String, DetailChange) -> Unit,
    today: LocalDate = LocalDate.now(),
    builtIn: List<ItemDetailsLayout.BuiltIn> = emptyList(),
    undo: () -> Unit = {},
) {
    var changed by remember(item.id) { mutableStateOf(false) }
    val reading = remember(item.factsJson) { ItemFacts.read(item.factsJson) }
    val newer = reading == ItemFacts.Reading.Newer
    val facts = (reading as? ItemFacts.Reading.Facts)?.facts ?: ItemFacts()
    val largeText = LocalDensity.current.fontScale > LARGE_TEXT
    val rows =
        remember(facts, today, builtIn, largeText) {
            val day = CivilDate.day(today.toString()) ?: 0
            // The original isn't kept on the item, so there is nothing to open for "source".
            ItemDetailsLayout.layout(facts, builtIn, day, largeText).flatMap { it.rows }.filter { it.part != "source" }
        }
    val caption = listOfNotNull(facts.type, facts.summary).joinToString(" · ")
    if (readOnly && rows.isEmpty() && caption.isEmpty() && !newer) return

    var showAll by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<DetailDraft?>(null) }
    val title = stringResource(R.string.details_section)
    val colors = ClearlistTheme.colors

    Column(Modifier.fillMaxWidth().testTag(DetailTags.SECTION)) {
        if (rows.isNotEmpty() || caption.isNotEmpty() || newer) StyleSectionTitle(title, Modifier.semantics { heading() })
        Column(Modifier.fillMaxWidth().styledCard().padding(vertical = 4.dp)) {
            if (newer) {
                BasicText(
                    stringResource(DesignR.string.details_newer_version),
                    Modifier.fillMaxWidth().padding(16.dp),
                    style = AppFont.app(15f).copy(color = colors.textSecondary),
                )
            }
            if (caption.isNotEmpty()) {
                BasicText(
                    caption,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    style = AppFont.app(14f).copy(color = colors.textSecondary),
                )
            }
            paired(rows.filter { showAll || !it.isFolded }).forEachIndexed { index, pair ->
                if (index > 0) Divider()
                Row(Modifier.fillMaxWidth()) {
                    for (row in pair) {
                        val line = line(row.part, facts, locale, today) ?: continue
                        Column(Modifier.weight(1f)) {
                            Entry(line, accent, readOnly, Modifier.fillMaxWidth()) {
                                editing = draftFor(row.part, facts, currency, locale)
                            }
                            if (!readOnly) {
                                ReadingOffers(
                                    facts,
                                    row.part,
                                    currency,
                                    locale,
                                    accent,
                                    onReading = { other ->
                                        change(row.part, if (other) DetailChange.OTHER_READING else DetailChange.CONFIRM)
                                        changed = true
                                    },
                                    onCurrency = { price ->
                                        val field = facts.fields.first { "fields:${it.id}" == row.part }
                                        draftFor(row.part, facts, currency, locale)?.let { draft ->
                                            val typed = MinorUnitsText.plain(price.minor, price.currency, locale)
                                            val money =
                                                draft.copy(kind = "money", text = typed, currency = price.currency, per = price.per)
                                            if (save(money.copy(name = field.label))) changed = true
                                        }
                                    },
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (rows.any { it.isFolded }) {
                Divider()
                Action(
                    if (showAll) stringResource(R.string.details_show_fewer) else stringResource(R.string.details_show_all, rows.size),
                    if (showAll) "chevron.up" else "chevron.down",
                    accent,
                    DetailTags.SHOW_ALL,
                ) { showAll = !showAll }
            }
            if (changed && !readOnly) {
                Divider()
                Action(stringResource(R.string.details_undo), "arrow.uturn.backward", accent, DetailTags.UNDO) {
                    undo()
                    changed = false
                }
            }
            if (!readOnly && !newer) {
                if (rows.isNotEmpty()) Divider()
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
            save = { save(it).also { kept -> if (kept) changed = true } },
            change = { part, what ->
                change(part, what)
                changed = true
            },
            onDismiss = { editing = null },
            moves = draft.part?.let { (facts.move(it, -1) != null) to (facts.move(it, 1) != null) } ?: (false to false),
        )
    }
}

private const val LARGE_TEXT = 1.3f

/** Halves stand two by two, as the layout paired them. */
private fun paired(rows: List<ItemDetailsLayout.Row>): List<List<ItemDetailsLayout.Row>> {
    val out = mutableListOf<List<ItemDetailsLayout.Row>>()
    for (row in rows) {
        val last = out.lastOrNull()
        if (row.isHalf && last?.singleOrNull()?.isHalf == true) out[out.lastIndex] = last + row else out += listOf(row)
    }
    return out
}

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

@Composable
private fun line(
    part: String,
    facts: ItemFacts,
    locale: Locale,
    today: LocalDate,
): Line? {
    val id = part.substringAfter(':')
    return when (part.substringBefore(':')) {
        "status" ->
            facts.status?.let {
                Line(
                    part,
                    stringResource(DesignR.string.details_status),
                    stringResource(detailStatus(it.value)),
                    mark = detailMark(it.basis),
                )
            }
        "fields" -> facts.fields.firstOrNull { it.id == id }?.let { fieldLine(part, it, locale, today) }
        "dates" ->
            facts.dates.firstOrNull { it.id == id }?.let {
                Line(
                    part,
                    stringResource(detailRole(it.role)),
                    detailDate(it.date, locale),
                    note =
                        listOfNotNull(
                            detailHowFar(it.date, today, it.role == ItemFacts.DateRole.EXPIRES),
                            detailMeaning(it.role)?.let { words -> stringResource(words) },
                        ).joinToString(" · ")
                            .ifEmpty { null },
                    mark = if (ItemFacts.isDoubtful(it)) DesignR.string.details_check_weekday else detailMark(it.basis),
                )
            }
        "places" ->
            facts.places.firstOrNull { it.id == id }?.let { place ->
                val words = listOfNotNull(place.name, place.address).joinToString(", ")
                val label =
                    if (place.role == ItemFacts.PlaceRole.TAKEN) DesignR.string.details_place_taken else DesignR.string.details_place
                val target =
                    if (place.lat != null && place.lon != null) "${place.lat},${place.lon}" else words
                Line(
                    part,
                    stringResource(label),
                    words.ifEmpty { target },
                    note = if (place.role == ItemFacts.PlaceRole.TAKEN) takenNote(place) else null,
                    mark = detailMark(place.basis),
                    open = R.string.details_open_map to { context -> context.openMap(target) },
                )
            }
        "links" ->
            facts.links.firstOrNull { it.id == id }?.let { link ->
                Line(
                    part,
                    stringResource(DesignR.string.details_link),
                    ItemFacts.host(link.url) ?: link.url,
                    note = if (link.from == ItemFacts.LinkOrigin.CODE) stringResource(DesignR.string.details_mark_code) else null,
                    open = R.string.details_open_link to { context -> context.openAddress(link.url) },
                )
            }
        else -> null
    }
}

/** How exact a photo's position is, and that it isn't where the thing is. */
@Composable
private fun takenNote(place: ItemFacts.Place): String =
    listOfNotNull(
        place.accuracy?.let { stringResource(R.string.place_within, it) },
        stringResource(R.string.place_taken_note),
    ).joinToString(" · ")

@Composable
private fun fieldLine(
    part: String,
    field: ItemFacts.Field,
    locale: Locale,
    today: LocalDate,
): Line {
    // A kind of value from another version: its own words, which can't be edited.
    val mark = if (ItemFacts.isDoubtful(field)) DesignR.string.details_check_weekday else detailMark(field.basis)
    val line = Line(part, field.label, detailValue(field, locale), mark = mark, editable = field.value != null)
    return when (val value = field.value) {
        is ItemFacts.Value.Place ->
            line.copy(open = R.string.details_open_map to { context -> context.openMap(value.text) })
        is ItemFacts.Value.Flag -> line.copy(symbol = if (value.flag) "checkmark.circle.fill" else "xmark.circle")
        is ItemFacts.Value.Date -> line.copy(note = detailHowFar(value.date, today))
        is ItemFacts.Value.Link -> line.copy(open = R.string.details_open_link to { context -> context.openAddress(value.url) })
        else -> line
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

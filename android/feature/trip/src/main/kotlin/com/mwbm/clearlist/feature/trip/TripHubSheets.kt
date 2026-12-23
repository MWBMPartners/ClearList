package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxBookingAnswering
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.BookingPlan
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.featureslogic.tripBudget
import com.mwbm.clearlist.core.featureslogic.tripTravellers
import com.mwbm.clearlist.feature.listdetail.EventDateDialog
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * A sheet of the trip hub: a bar with [leading] (closes) and, when given, [trailing], over a scrolling form. Back, the dim
 * and a swipe close it unless [dismissible] is false (something typed isn't saved yet).
 */
@Composable
internal fun HubSheet(
    title: String,
    leading: String?,
    onDismiss: () -> Unit,
    closeTag: String,
    dismissible: Boolean = true,
    trailing: String? = null,
    trailingTag: String = "",
    onTrailing: (close: () -> Unit) -> Unit = {},
    body: (@Composable (close: () -> Unit) -> Unit)? = null,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large), dismissible = dismissible)
    val scope = rememberCoroutineScope()
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            onDismiss()
        }
    }
    val colors = ClearlistTheme.colors
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = false, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            if (body != null) {
                body(close)
                return@Column
            }
            // Between two buttons a long title is cut to a couple of letters on a narrow or large-text screen: it goes below.
            val below = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < TITLE_ROOM
            SheetBar(
                if (below) "" else title,
                height = BAR_HEIGHT,
                leading = leading?.let { { BarButton(it, closeTag, close) } },
                trailing = trailing?.let { { BarButton(it, trailingTag) { onTrailing(close) } } },
            )
            if (below) {
                BasicText(
                    title,
                    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp).semantics { heading() },
                    style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold),
                )
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 32.dp),
            ) { content(close) }
        }
    }
}

private val BAR_HEIGHT = 56.dp

/** The width, in dp per unit of font scale, under which a title between two buttons doesn't fit. */
private const val TITLE_ROOM = 360f

@Composable
private fun BarButton(
    title: String,
    tag: String,
    onClick: () -> Unit,
) {
    SheetButton(
        title,
        appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold),
        Modifier.testTag(tag),
        onClick = onClick,
    )
}

/** Words outside a card, aligned with the cards' text. */
@Composable
internal fun SheetNote(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = appText(13f, formSecondaryText()),
) {
    BasicText(text, modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp), style = style)
}

/** Why the last tap didn't go through, read out as it appears. */
@Composable
internal fun SheetError(text: String) {
    SheetNote(
        text,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("trip-sheet-error"),
        appText(13f, WarningText.color()),
    )
}

/** A field in a card: [prompt] while it is empty, [label] for TalkBack. */
@Composable
internal fun HubField(
    position: FormRowPosition,
    value: String,
    onChange: (String) -> Unit,
    prompt: String,
    label: String,
    tag: String,
    keyboard: KeyboardType,
    /** What is wrong with what was typed, under the field. */
    warning: String? = null,
    /** What the field is, above it once it holds something and its prompt has gone. */
    caption: String? = null,
) {
    val colors = ClearlistTheme.colors
    FormRow(position) {
        Column(Modifier.weight(1f)) {
            caption?.takeIf { value.isNotEmpty() }?.let {
                BasicText(it, Modifier.clearAndSetSemantics {}, style = appText(13f, formSecondaryText()))
            }
            Box {
                if (value.isEmpty()) BasicText(prompt, style = formBody(formSecondaryText()))
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = formBody(colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                    modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label },
                )
            }
            warning?.let { BasicText(it, style = appText(13f, WarningText.color())) }
        }
    }
}

/** Lines of text in a card's row, read as one. */
@Composable
internal fun HubTextRow(
    position: FormRowPosition,
    tag: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    FormRow(position, Modifier.testTag(tag).semantics(mergeDescendants = true) {}) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

// Travellers and budget

@Composable
internal fun TripFactsSheet(
    ui: TripHubUi,
    actions: TripHubActions,
    onDismiss: () -> Unit,
) {
    val root = ui.facts?.root ?: return
    val locale = LocalLocale.current.platformLocale
    val systemCurrency =
        remember(locale) {
            runCatching {
                java.util.Currency
                    .getInstance(locale)
                    .currencyCode
            }.getOrNull()
        }
    var travellers by rememberSaveable { mutableStateOf(root.tripTravellers?.toString().orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(root.tripBudget?.currency ?: systemCurrency ?: "USD") }
    var budget by rememberSaveable {
        mutableStateOf(
            root.tripBudget?.let { money -> MinorUnitsText.plain(money.minor ?: 0, money.currency ?: currency, locale) }.orEmpty(),
        )
    }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save(close: () -> Unit) {
        if (saving) return
        val people = TripHubText.typedTravellers(travellers)
        val money = TripHubText.typedBudget(budget, currency, locale)
        if (people == null) {
            error = R.string.trip_hub_people_invalid
            return
        }
        if (money == null) {
            error = R.string.trip_hub_amount_invalid
            return
        }
        saving = true
        scope.launch {
            when (actions.saveFacts(people.value, money.value)) {
                FactsSaved.OK -> close()
                FactsSaved.TOO_LARGE -> error = R.string.trip_hub_amount_large
                FactsSaved.FAILED -> error = R.string.trip_hub_save_failed
            }
            saving = false
        }
    }

    HubSheet(
        stringResource(R.string.trip_hub_facts_sheet),
        leading = stringResource(R.string.trip_cancel),
        onDismiss = onDismiss,
        closeTag = "trip-facts-cancel",
        trailing = stringResource(R.string.trip_hub_save),
        trailingTag = "trip-facts-save",
        onTrailing = ::save,
    ) {
        if (root.isSharedRemotely) SheetNote(stringResource(R.string.trip_hub_shared_note))
        val prompt = stringResource(R.string.trip_hub_people_prompt)
        val label = stringResource(R.string.trip_hub_people_label)
        val none = stringResource(R.string.trip_hub_no_budget)
        val amount = stringResource(R.string.trip_hub_budget_label)
        val currencyTitle = stringResource(R.string.trip_hub_currency)
        FormSections(
            listOf(
                FormSection(
                    stringResource(R.string.trip_hub_people_header),
                    listOf { position ->
                        HubField(position, travellers, { travellers = it }, prompt, label, "trip-travellers", KeyboardType.Number)
                    },
                    footer = stringResource(R.string.trip_hub_people_footer),
                ),
                FormSection(
                    stringResource(R.string.trip_hub_budget_header),
                    listOf(
                        { position ->
                            HubField(position, budget, { budget = it }, none, amount, "trip-budget", KeyboardType.Decimal)
                        },
                        { position ->
                            Box {
                                FormActionRow(
                                    position,
                                    currencyTitle,
                                    { picking = true },
                                    Modifier.testTag("trip-budget-currency"),
                                    value = currency,
                                )
                                val common = remember(locale) { CurrencyCatalog.entries(locale).common }
                                ContextMenu(
                                    picking,
                                    onDismiss = { picking = false },
                                    entries =
                                        common.map {
                                            MenuEntry(it.code, null, subtitle = it.name, checked = it.code == currency) {
                                                currency = it.code
                                            }
                                        },
                                )
                            }
                        },
                    ),
                ),
            ),
        )
        error?.let { SheetError(stringResource(it)) }
    }
}

// A booking's changes

/**
 * What a confirmation says against the plan it is about (V2 P7-3, API_CONTRACT §18.4; iOS ViewsBookingChangeSheet.swift):
 * each difference with what the plan says now and what the message says, accepted one at a time; nothing is written before
 * a tap. A cancellation crosses the plan out and never deletes it.
 */
@Composable
internal fun BookingChangeSheet(
    itemId: UUID,
    ui: TripHubUi,
    canEdit: Boolean,
    actions: TripHubActions,
    /** A new message from the Smart Inbox to compare; null compares what was kept of the plan's own. */
    request: InboxBookingRequest? = null,
    /** With [request]: what was answered of its action, and where to keep an answer. */
    answering: InboxBookingAnswering? = null,
    /** On closing: whether the person accepted anything. */
    onClosed: (acted: Boolean) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val facts = ui.facts ?: return
    val words = rememberHubText()
    val item = bookingPlan(facts, itemId)
    val review = remember(item?.id, request) { item?.let { actions.review(it.id, request, answering) } }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val done = {
        val acted = review != null && (review.cancelled || review.done.values.any { it != ChangeState.OFFERED })
        item?.let { actions.closeReview(it.id) }
        onDismiss()
        onClosed(acted)
    }
    HubSheet(
        stringResource(R.string.booking_change_title),
        leading = null,
        onDismiss = done,
        closeTag = "",
        trailing = stringResource(R.string.booking_change_done),
        trailingTag = "booking-done",
        onTrailing = { close -> close() },
    ) {
        if (item == null) {
            SheetNote(stringResource(R.string.booking_change_gone), Modifier.testTag("booking-gone"))
            return@HubSheet
        }
        if (review == null) return@HubSheet
        val first = review.first
        val verdict = first.result.verdict
        val input = input(facts, item, review.said, review.request)
        val plan = item.id.toString()
        val summary =
            stringResource(
                when (verdict) {
                    "cancellation" -> R.string.booking_change_cancellation
                    "duplicate" -> R.string.booking_change_duplicate
                    "unrelated" -> R.string.booking_change_unrelated
                    else -> R.string.booking_change_accept_note
                },
            )
        val shared = stringResource(R.string.trip_hub_shared_note)
        FormSections(
            listOf(
                FormSection(
                    null,
                    listOf { position ->
                        HubTextRow(position, "booking-change") {
                            BasicText(item.name, style = formBody(ClearlistTheme.colors.text, FontWeight.SemiBold))
                            BasicText(summary, style = appText(13f, formSecondaryText()))
                            if (facts.root.isSharedRemotely && canEdit) {
                                BasicText(shared, style = appText(13f, formSecondaryText()))
                            }
                        }
                    },
                ),
            ),
        )
        if (verdict == "cancellation") {
            val crossed = stringResource(R.string.booking_change_cancelled_done)
            val crossOut = stringResource(R.string.booking_change_cross_out)
            val rows: List<@Composable (FormRowPosition) -> Unit> =
                if (review.cancelled) {
                    listOf { position -> StatusRow(position, "checkmark.circle.fill", crossed) }
                } else if (review.declinedCancel) {
                    val declined = words.status(ChangeState.DECLINED)
                    listOf { position -> StatusRow(position, "minus.circle", declined) }
                } else {
                    val crossRow: @Composable (FormRowPosition) -> Unit = { position ->
                        FormActionRow(
                            position,
                            crossOut,
                            {
                                if (!busy) {
                                    busy = true
                                    scope.launch {
                                        val written = actions.cancelBooking(item.id)
                                        review.cancelled = written
                                        review.failed = !written
                                        if (written) review.answering?.record?.invoke(cancelPart(plan), true)
                                        busy = false
                                    }
                                }
                            },
                            Modifier.testTag("booking-cancel"),
                            symbol = "strikethrough",
                            titleStyle = formBody(ClearlistTheme.tokens.system.red),
                        )
                    }
                    val keep = stringResource(R.string.booking_change_keep_booking)
                    val keepRow: @Composable (FormRowPosition) -> Unit = { position ->
                        HubButtonRow(position, keep, "booking-keep-booking", {
                            review.answering?.record?.invoke(cancelPart(plan), false)
                            review.declinedCancel = true
                        })
                    }
                    listOfNotNull(crossRow.takeIf { canEdit }, keepRow.takeIf { review.answering != null })
                }
            FormSections(listOf(FormSection(null, rows, footer = stringResource(R.string.booking_change_cross_out_footer))))
        } else if (verdict != "unrelated") {
            val current = BookingPlan.compare(input).result.changes
            FormSections(
                TripHubText.rows(first.result.changes, current, review.done).map { row ->
                    val decline: (() -> Unit)? =
                        review.answering?.let { answering ->
                            {
                                if (!busy) {
                                    busy = true
                                    answering.record(changePart(plan, row.change), false)
                                    review.done = review.done + (row.change.field to ChangeState.DECLINED)
                                    scope.launch {
                                        actions.rememberBooking(item.id, review)
                                        busy = false
                                    }
                                }
                            }
                        }
                    changeSection(row, words, canEdit, decline) {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                val edit = actions.acceptBooking(item.id, row.change, input, remembers = review.answering == null)
                                review.failed = edit == null
                                if (edit != null) {
                                    val state = TripHubText.state(row.change.field, edit)
                                    review.done = review.done + (row.change.field to state)
                                    if ("end" in edit.cleared) review.cleared = true
                                    review.answering?.record?.invoke(changePart(plan, row.change), state != ChangeState.KEPT)
                                    actions.rememberBooking(item.id, review)
                                }
                                busy = false
                            }
                        }
                    }
                },
            )
            if (review.cleared) SheetNote(stringResource(R.string.booking_change_end_cleared))
            first.unplacedNumber?.let { SheetNote(stringResource(R.string.booking_change_unplaced, it)) }
        }
        if (review.failed) SheetError(stringResource(R.string.booking_change_failed))
    }
}

@Composable
private fun StatusRow(
    position: FormRowPosition,
    symbol: String,
    text: String,
) {
    FormRow(position, Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Box(Modifier.padding(end = 10.dp)) { Symbol(symbol, 17f, ClearlistTheme.colors.text) }
        BasicText(text, Modifier.weight(1f), style = appText(13f, ClearlistTheme.colors.text))
    }
}

@Composable
private fun changeSection(
    row: ChangeRow,
    words: TripHubText,
    canEdit: Boolean,
    decline: (() -> Unit)?,
    accept: () -> Unit,
): FormSection {
    val change = row.change
    val name = words.field(change.field)
    val old = words.value(change.field, change.old)
    val new = words.value(change.field, change.new)
    val note = words.byHand(change.byHand)
    val plan = stringResource(R.string.booking_change_plan, old)
    val message = stringResource(R.string.booking_change_message, new)
    val use = stringResource(R.string.booking_change_use, new)
    val spoken = stringResource(R.string.booking_change_accept_spoken, name.lowercase(), new)
    val keep = stringResource(R.string.booking_change_keep)
    val keepSpoken = stringResource(R.string.booking_change_keep_spoken, name.lowercase())
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    rows += { position ->
        HubTextRow(position, "booking-change-${change.field}") {
            BasicText(plan, style = formBody(ClearlistTheme.colors.text))
            BasicText(message, style = formBody(ClearlistTheme.colors.text, FontWeight.SemiBold))
            note?.let { BasicText(it, style = appText(13f, WarningText.color())) }
        }
    }
    if (row.state != ChangeState.OFFERED) {
        val status = words.status(row.state)
        val symbol =
            when (row.state) {
                ChangeState.KEPT -> "exclamationmark.triangle"
                ChangeState.DECLINED -> "minus.circle"
                else -> "checkmark.circle.fill"
            }
        rows += { position -> StatusRow(position, symbol, status) }
    } else {
        if (canEdit) rows += { position -> HubButtonRow(position, use, "booking-accept-${change.field}", accept, spoken) }
        if (decline != null) {
            rows += { position -> HubButtonRow(position, keep, "booking-keep-${change.field}", decline, keepSpoken) }
        }
    }
    return FormSection(name, rows)
}

/** A card's row that is a button, in the accent; its words wrap. */
@Composable
internal fun HubButtonRow(
    position: FormRowPosition,
    title: String,
    tag: String,
    onClick: () -> Unit,
    spoken: String? = null,
    enabled: Boolean = true,
) {
    val color = if (enabled) ClearlistTheme.colors.accent else formSecondaryText()
    FormRow(
        position,
        Modifier
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken }),
    ) { BasicText(title, Modifier.weight(1f), style = formBody(color, FontWeight.SemiBold)) }
}

// Copying a trip

private val COPY_PARTS =
    listOf(
        "plans" to R.string.trip_copy_part_plans,
        "places" to R.string.trip_copy_part_places,
        "lists" to R.string.trip_copy_part_lists,
        "notes" to R.string.trip_copy_part_notes,
        "budget" to R.string.trip_copy_part_budget,
    )

/**
 * Copying a finished trip (V2 P7-4, API_CONTRACT §18.5; iOS ViewsTripCopySheet.swift): a new first day and the parts to
 * take, a preview of what the copy holds and what stays behind, then Copy. One token per sheet, so Copy tapped twice makes
 * one trip. The copy is always the person's own.
 */
@Composable
internal fun TripCopySheet(
    ui: TripHubUi,
    actions: TripHubActions,
    onOpen: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val facts = ui.facts ?: return
    val words = rememberHubText()
    val zone = ZoneId.systemDefault()
    var start by rememberSaveable {
        mutableStateOf(
            ui.now
                .atZone(zone)
                .toLocalDate()
                .plusDays(7)
                .toString(),
        )
    }
    var parts by rememberSaveable { mutableStateOf(COPY_PARTS.joinToString(",") { it.first }) }
    val token = rememberSaveable { UUID.randomUUID().toString() }
    var copied by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedName by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // The last preview, with the day and parts it is of.
    var previewed by remember { mutableStateOf<Pair<String, com.mwbm.clearlist.core.data.TripCopyPreview?>?>(null) }
    val chosen = COPY_PARTS.map { it.first }.filter { it in parts.split(",") }
    LaunchedEffect(start, parts, facts, ui.bills, ui.votes, ui.members) {
        previewed = "$start|$parts" to actions.copyPreview(start, chosen, UUID.fromString(token))
    }
    val scope = rememberCoroutineScope()
    val locale = LocalLocale.current.platformLocale
    HubSheet(
        stringResource(R.string.trip_copy_title),
        leading = stringResource(if (copied == null) R.string.trip_cancel else R.string.trip_copy_done_button),
        onDismiss = onDismiss,
        closeTag = "trip-copy-close",
    ) { close ->
        val made = copied
        if (made != null) {
            val done = stringResource(R.string.trip_copy_copied, copiedName)
            val open = stringResource(R.string.trip_copy_open)
            FormSections(
                listOf(
                    FormSection(
                        null,
                        listOf(
                            { position -> StatusRow(position, "checkmark.circle.fill", done) },
                            { position ->
                                HubButtonRow(position, open, "trip-copy-open", {
                                    onOpen(UUID.fromString(made))
                                    close()
                                })
                            },
                        ),
                    ),
                ),
            )
            return@HubSheet
        }
        val first = stringResource(R.string.trip_copy_start)
        val day = LocalDate.parse(start)
        val formatted = TripText.headerDate(start, locale)
        val toggles: List<@Composable (FormRowPosition) -> Unit> =
            COPY_PARTS.map { (part, title) ->
                val name = stringResource(title)
                val row: @Composable (FormRowPosition) -> Unit = { position ->
                    FormToggleRow(
                        position,
                        name,
                        part in chosen,
                        { on -> parts = (if (on) chosen + part else chosen - part).joinToString(",") },
                        Modifier.testTag("trip-copy-part-$part"),
                    )
                }
                row
            }
        FormSections(
            listOf(
                FormSection(
                    null,
                    listOf { position ->
                        FormActionRow(position, first, { picking = true }, Modifier.testTag("trip-copy-start"), value = formatted)
                    },
                ),
                FormSection(stringResource(R.string.trip_copy_what), toggles),
            ),
        )
        if (picking) {
            EventDateDialog(day.atTime(12, 0).atZone(zone).toInstant(), zone, ClearlistTheme.colors.accent, { picking = false }) {
                start = it.toString()
                picking = false
            }
        }
        // Never the preview of another day or other parts: Copy would make that trip.
        val shown = previewed?.takeIf { it.first == "$start|$parts" }?.second ?: return@HubSheet
        val result = shown.result
        if (result.status != "ok") {
            SheetNote(stringResource(R.string.trip_copy_refused), style = appText(13f, WarningText.color()))
            return@HubSheet
        }
        val bare = stringResource(R.string.trip_copy_bare)
        val yours = stringResource(R.string.trip_copy_yours)
        val never = stringResource(R.string.trip_copy_never)
        val older = stringResource(R.string.trip_copy_older_budget)
        val span = result.firstDay?.let { TripText.dayRange(it, result.lastDay, locale) }
        val counts = words.counts(result.counts)
        val left = result.leftOut.mapNotNull(words::leftOut)
        val sections = mutableListOf<FormSection>()
        sections +=
            FormSection(
                stringResource(R.string.trip_copy_section),
                listOf { position ->
                    HubTextRow(position, "trip-copy-preview") {
                        val body = formBody(ClearlistTheme.colors.text)
                        span?.let { BasicText(it, style = body) }
                        BasicText(if (counts.isEmpty()) bare else counts.joinToString(", "), style = body)
                        BasicText(yours, style = appText(13f, formSecondaryText()))
                    }
                },
            )
        if (shown.namesWithReferences.isNotEmpty()) {
            sections +=
                FormSection(
                    stringResource(R.string.trip_copy_references),
                    shown.namesWithReferences.map { name ->
                        val row: @Composable (FormRowPosition) -> Unit = { position ->
                            FormRow(position, Modifier.testTag("trip-copy-references")) {
                                Box(Modifier.padding(end = 10.dp)) {
                                    Symbol("exclamationmark.triangle", 17f, WarningText.color())
                                }
                                BasicText(name.name, Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
                            }
                        }
                        row
                    },
                    footer = stringResource(R.string.trip_copy_references_footer),
                )
        }
        val olderBudget = facts.lists.any { (it.budget ?: 0.0) > 0 }
        sections +=
            FormSection(
                stringResource(R.string.trip_copy_left),
                listOf { position ->
                    HubTextRow(position, "trip-copy-left-out") {
                        val small = appText(13f, ClearlistTheme.colors.text)
                        left.forEach { BasicText(it, style = small) }
                        BasicText(never, style = small)
                        if (olderBudget) BasicText(older, style = small)
                    }
                },
            )
        val go = stringResource(R.string.trip_copy_go)
        sections +=
            FormSection(
                null,
                listOf { position ->
                    HubButtonRow(position, go, "trip-copy-go", {
                        if (!busy) {
                            busy = true
                            error = null
                            scope.launch {
                                val id = actions.copy(result)
                                if (id == null) {
                                    error = R.string.trip_copy_failed
                                } else {
                                    copiedName =
                                        result.lists
                                            .firstOrNull()
                                            ?.name
                                            .orEmpty()
                                    copied = id.toString()
                                }
                                busy = false
                            }
                        }
                    })
                },
            )
        FormSections(sections)
        error?.let { SheetError(stringResource(it)) }
    }
}

// On the plan's own page

/**
 * A booking's cancel-by date, and the way back to what its last confirmation said where this device kept it (iOS
 * `BookingPlanRows`), at the end of Item Details' Plan card. Draws nothing for a plan with neither.
 */
@Composable
internal fun BookingPlanRows(
    itemId: UUID,
    ui: TripHubUi,
    actions: TripHubActions,
    canEdit: Boolean,
    onCompare: () -> Unit,
) {
    val facts = ui.facts ?: return
    val words = rememberHubText()
    val (stop, item) = facts.find(itemId.toString()) ?: return
    val cancelBy = words.cancelBy(item.cancelByText, ui.now.epochSecond)
    val offered =
        remember(facts, itemId) {
            val plan = bookingPlan(facts, itemId)
            val said = plan?.bookingSaid
            plan != null &&
                said != null &&
                BookingPlan
                    .compare(input(facts, plan, said))
                    .result.changes
                    .isNotEmpty()
        }
    if (cancelBy == null && !offered && !canEdit) return
    Column(Modifier.fillMaxWidth()) {
        HubDivider()
        cancelBy?.let {
            BasicText(
                it,
                Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("plan-cancel-by"),
                style = appText(13f, ClearlistTheme.colors.textSecondary),
            )
        }
        CancelByControl(item, facts.zone(stop), ui.now, actions, canEdit)
        if (offered) {
            HubAction(stringResource(R.string.booking_change_compare), "doc.on.doc", "plan-compare-booking", onCompare)
        }
    }
}

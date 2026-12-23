package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.ServerBounds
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
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BookingDraft
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import kotlinx.coroutines.launch
import java.util.Locale

// Review Booking (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11; iOS ViewsBookingReviewView.swift): the
// proposals and one row per plan the booking made; nothing is written until Add. Every string from the booking is shown as
// plain text (BasicText takes a String: no markup, no links).

/** What Review Booking's controls do (the model's edits). */
internal class BookingReviewActions(
    val choose: (BookingTripChoice) -> Unit = {},
    val setTripDates: (Boolean) -> Unit = {},
    val setStop: (index: Int, on: Boolean) -> Unit = { _, _ -> },
    val setIncluded: (key: String, included: Boolean) -> Unit = { _, _ -> },
    val rename: (key: String, name: String) -> Unit = { _, _ -> },
    val retarget: (key: String, target: BookingTarget) -> Unit = { _, _ -> },
    /** F8 §2: a hotel's check-in and check-out to the stop it is near. */
    val moveToNearStop: (key: String) -> Unit = {},
)

internal fun reviewActions(model: BookingImportViewModel): BookingReviewActions =
    BookingReviewActions(
        choose = model::choose,
        setTripDates = model::setTripDates,
        setStop = model::setStop,
        setIncluded = model::setIncluded,
        rename = model::rename,
        retarget = model::retarget,
        moveToNearStop = model::moveToNearStop,
    )

/** Phase 3 (`booking-review`): the note, "Add to" (a shared booking's), the proposals and the plans. */
@Composable
internal fun BookingReviewContent(
    state: BookingImportState,
    actions: BookingReviewActions,
) {
    val review = state.review ?: return
    val locale = LocalConfiguration.current.locales[0]
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val newTrip = stringResource(R.string.booking_new_trip)
    val tripName = review.choices.firstOrNull { it.target == BookingTarget.NotInStop }?.name ?: review.choices.firstOrNull()?.name ?: "Trip"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("booking-review")) {
        FormSections(
            buildList {
                add(
                    FormSection(
                        null,
                        buildList {
                            add { position ->
                                FormRow(position) {
                                    BasicText(
                                        stringResource(R.string.booking_review_note),
                                        Modifier.testTag("booking-note"),
                                        style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                    )
                                }
                            }
                            if (state.read?.truncated == true) {
                                add { position ->
                                    FormRow(position) {
                                        BasicText(
                                            stringResource(R.string.booking_truncated),
                                            Modifier.testTag("booking-truncated"),
                                            style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                                        )
                                    }
                                }
                            }
                        },
                    ),
                )
                if (state.isShared) {
                    add(
                        FormSection(
                            stringResource(R.string.booking_add_to),
                            listOf { position -> TargetRow(position, state, newTrip, actions.choose) },
                        ),
                    )
                }
                review.tripDates?.let { dates ->
                    val range = TripText.dayRange(dates.firstDay, dates.lastDay, locale)
                    add(
                        FormSection(
                            stringResource(R.string.booking_trip_dates_header),
                            listOf { position ->
                                FormToggleRow(
                                    position,
                                    stringResource(R.string.booking_trip_dates, range),
                                    review.acceptsTripDates,
                                    actions.setTripDates,
                                    Modifier.testTag("booking-trip-dates"),
                                    caption = dates.city?.let { stringResource(R.string.booking_trip_place, it) },
                                    // A new trip always takes its dates.
                                    enabled = state.tripChoice != BookingTripChoice.NewTrip,
                                )
                            },
                        ),
                    )
                }
                if (review.stops.isNotEmpty()) {
                    add(
                        FormSection(
                            stringResource(R.string.booking_new_stops),
                            review.stops.mapIndexed { index, stop ->
                                { position: FormRowPosition ->
                                    FormToggleRow(
                                        position,
                                        stringResource(
                                            R.string.booking_new_stop,
                                            stop.name,
                                            TripText.dayRange(stop.firstDay, stop.lastDay, locale),
                                        ),
                                        review.acceptsStop(index),
                                        { on -> actions.setStop(index, on) },
                                        Modifier.testTag("booking-stop-$index"),
                                    )
                                }
                            },
                        ),
                    )
                }
                add(
                    FormSection(
                        stringResource(R.string.booking_plans),
                        review.drafts.mapIndexed { index, draft ->
                            { position: FormRowPosition ->
                                PlanRow(position, draft, index, review, tripName, locale, actions) { editing = draft.key }
                            }
                        },
                    ),
                )
            },
        )
        Spacer(Modifier.height(32.dp))
    }
    editing?.let { key ->
        BookingRowEditor(state, key, actions, onDone = { editing = null })
    }
}

/** "Add to" (iOS `Picker`, `booking-target`): the chosen trip, and a menu of the person's trips and New Trip. */
@Composable
private fun TargetRow(
    position: FormRowPosition,
    state: BookingImportState,
    newTripName: String,
    choose: (BookingTripChoice) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = state.tripChoice
    val shown =
        (current as? BookingTripChoice.Existing)?.let { c -> state.tripOptions.firstOrNull { it.id == c.rootId }?.name } ?: newTripName
    val entries =
        state.tripOptions.map { trip ->
            MenuEntry(
                trip.name,
                null,
                checked = current == BookingTripChoice.Existing(trip.id),
                tag = "booking-target-${trip.id.toString().lowercase()}",
            ) { choose(BookingTripChoice.Existing(trip.id)) }
        } +
            MenuEntry(newTripName, null, checked = current == BookingTripChoice.NewTrip, tag = "booking-target-new") {
                choose(BookingTripChoice.NewTrip)
            }
    Box {
        FormRow(position, Modifier.clickable(role = Role.Button) { open = true }.testTag("booking-target")) {
            BasicText(stringResource(R.string.booking_target_row), Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
            Spacer(Modifier.width(8.dp))
            BasicText(shown, style = formBody(formSecondaryText()), maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Symbol("chevron.down", 14f, formSecondaryText())
        }
        ContextMenu(open, { open = false }, entries)
    }
}

/**
 * One plan of the booking (`booking-row-<i>`, with its check `booking-row-toggle-<i>`). F8 §2: a hotel near another stop than
 * its dates says so (`booking-near-stop-<i>`), and TalkBack offers "Move to Cape Town" (iOS `accessibilityActions`); the editor
 * has the button too.
 */
@Composable
private fun PlanRow(
    position: FormRowPosition,
    draft: BookingDraft,
    index: Int,
    review: BookingReview,
    tripName: String,
    locale: Locale,
    actions: BookingReviewActions,
    onEdit: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val resources = LocalContext.current.resources
    val target = BookingRowText.targetLine(resources, draft, review.choices, tripName)
    // F8 §2: a hotel near another stop than its dates says so, one tap from moving there (in its editor).
    val near = review.nearStop(draft)
    val label = BookingRowText.spokenLabel(resources, draft, target, locale, near?.name)
    val moveLabel = near?.let { stringResource(R.string.booking_move_to_stop, it.name) }
    val value = stringResource(if (draft.included) R.string.booking_included else R.string.booking_not_included)
    val toggleLabel = stringResource(R.string.booking_include_in_trip)
    val toggleValue = stringResource(if (draft.included) R.string.booking_toggle_on else R.string.booking_toggle_off)
    val editLabel = stringResource(R.string.booking_edit_action)
    val flip = { actions.setIncluded(draft.key, !draft.included) }
    FormRow(position, vertical = 8.dp) {
        Box(
            Modifier
                .size(48.dp)
                .testTag("booking-row-toggle-$index")
                .clickable(role = Role.Switch, onClick = flip)
                .clearAndSetSemantics {
                    contentDescription = toggleLabel
                    stateDescription = toggleValue
                    toggleableState = if (draft.included) ToggleableState.On else ToggleableState.Off
                    role = Role.Switch
                    onClick {
                        flip()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Symbol(
                if (draft.included) "checkmark.circle.fill" else "circle",
                22f,
                if (draft.included) colors.accent else formSecondaryText(),
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier
                .weight(1f)
                .testTag("booking-row-$index")
                .clickable(role = Role.Button, onClick = onEdit)
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = value
                    role = Role.Button
                    onClick {
                        onEdit()
                        true
                    }
                    customActions =
                        listOf(
                            CustomAccessibilityAction(toggleLabel) {
                                flip()
                                true
                            },
                            CustomAccessibilityAction(editLabel) {
                                onEdit()
                                true
                            },
                        ) +
                        listOfNotNull(
                            moveLabel?.let {
                                CustomAccessibilityAction(it) {
                                    actions.moveToNearStop(draft.key)
                                    true
                                }
                            },
                        )
                },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.TopCenter) { Symbol(kindSymbol(draft.kind), 17f, formSecondaryText()) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                BasicText(
                    draft.name,
                    style = appText(17f, colors.text),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    BookingRowText.detailLine(resources, draft, locale),
                    style = formTextStyle(AppTextStyle.SUBHEADLINE, formSecondaryText()),
                )
                BasicText(target, style = formTextStyle(AppTextStyle.SUBHEADLINE, formSecondaryText()))
                if (draft.flags.duplicate) {
                    BasicText(
                        stringResource(R.string.booking_duplicate),
                        Modifier.testTag("booking-duplicate-$index"),
                        style = formTextStyle(AppTextStyle.CAPTION, WarningText.color()),
                    )
                }
                if (draft.flags.zoneGuessed) {
                    BasicText(
                        stringResource(R.string.booking_zone_guessed),
                        style = formTextStyle(AppTextStyle.CAPTION, WarningText.color()),
                    )
                }
                near?.let {
                    BasicText(
                        stringResource(R.string.booking_near_stop, it.name),
                        Modifier.testTag("booking-near-stop-$index"),
                        style = formTextStyle(AppTextStyle.CAPTION, WarningText.color()),
                    )
                }
            }
        }
    }
}

/**
 * The kind's symbol (iOS `BookingText.symbol`: airplane, tram.fill, bus.fill, ferry.fill, bed.double.fill, car.fill, ticket.fill,
 * fork.knife, calendar): the design system's drawables, with the iOS names.
 */
internal fun kindSymbol(kind: BookingKind): String =
    when (kind) {
        BookingKind.FLIGHT -> "airplane"
        BookingKind.TRAIN -> "tram.fill"
        BookingKind.BUS -> "bus.fill"
        BookingKind.FERRY -> "ferry.fill"
        BookingKind.HOTEL -> "bed.double.fill"
        BookingKind.CAR -> "car.fill"
        BookingKind.EVENT -> "ticket.fill"
        BookingKind.RESTAURANT -> "fork.knife"
        BookingKind.OTHER -> "calendar"
    }

/**
 * Edit Plan (iOS `BookingRowEditor`, `booking-row-edit-<i>`): the name, the stop it goes to, and Include. Times and days are
 * changed afterwards, in Item Details. F8 §2: a hotel near another stop than its dates has "Move to Cape Town"
 * (`booking-edit-near-stop`) under the Stop picker, and the Stop section's footer says why.
 */
@Composable
private fun BookingRowEditor(
    state: BookingImportState,
    key: String,
    actions: BookingReviewActions,
    onDone: () -> Unit,
) {
    val review = state.review ?: return
    val colors = ClearlistTheme.colors
    val index = review.drafts.indexOfFirst { it.key == key }.coerceAtLeast(0)
    val draft = review.drafts.firstOrNull { it.key == key } ?: return
    var name by rememberSaveable(key) { mutableStateOf(draft.name) }
    var stopOpen by remember { mutableStateOf(false) }
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Large)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDone)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val titles =
        review.choices.associate { choice ->
            choice.target to
                if (choice.target == BookingTarget.NotInStop) stringResource(R.string.booking_target_trip, choice.name) else choice.name
        }
    val stopEntries =
        review.choices.map { choice ->
            MenuEntry(titles.getValue(choice.target), null, checked = draft.target == choice.target) {
                actions.retarget(key, choice.target)
            }
        }
    val stopName = titles[draft.target].orEmpty()
    val near = review.nearStop(draft)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize().testTag("booking-row-edit-$index").semantics { paneTitle = "" }) {
            SheetBar(
                stringResource(R.string.booking_edit_title),
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                trailing = {
                    SheetButton(
                        stringResource(R.string.booking_done),
                        appText(17f, colors.text, FontWeight.SemiBold),
                        modifier = Modifier.testTag("booking-edit-done"),
                    ) { close() }
                },
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                FormSections(
                    listOf(
                        FormSection(
                            stringResource(R.string.booking_name),
                            listOf { position ->
                                FormRow(position) {
                                    BasicTextField(
                                        name,
                                        { typed ->
                                            val cut = ServerBounds.text(typed, ServerBounds.NAME_LENGTH)
                                            name = cut
                                            actions.rename(key, cut)
                                        },
                                        Modifier.fillMaxWidth().testTag("booking-edit-name"),
                                        textStyle = formBody(colors.text),
                                        cursorBrush = SolidColor(colors.accent),
                                        singleLine = true,
                                    )
                                }
                            },
                        ),
                        FormSection(
                            stringResource(R.string.booking_stop),
                            buildList {
                                add { position ->
                                    Box {
                                        FormRow(
                                            position,
                                            Modifier.clickable(role = Role.Button) { stopOpen = true }.testTag("booking-edit-stop"),
                                        ) {
                                            BasicText(
                                                stringResource(R.string.booking_stop),
                                                Modifier.weight(1f),
                                                style = formBody(colors.text),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            BasicText(stopName, style = formBody(formSecondaryText()), maxLines = 1)
                                            Spacer(Modifier.width(8.dp))
                                            Symbol("chevron.down", 14f, formSecondaryText())
                                        }
                                        ContextMenu(stopOpen, { stopOpen = false }, stopEntries)
                                    }
                                }
                                // F8 §2: the hotel's stop by where it is, one tap away; its check-in and check-out move together.
                                near?.let { stop ->
                                    add { position ->
                                        FormActionRow(
                                            position,
                                            stringResource(R.string.booking_move_to_stop, stop.name),
                                            onClick = { actions.moveToNearStop(key) },
                                            modifier = Modifier.testTag("booking-edit-near-stop"),
                                        )
                                    }
                                }
                            },
                            footer = near?.let { stringResource(R.string.booking_near_stop_note, it.name) },
                        ),
                        FormSection(
                            null,
                            listOf { position ->
                                FormToggleRow(
                                    position,
                                    stringResource(R.string.booking_include),
                                    draft.included,
                                    { on -> actions.setIncluded(key, on) },
                                    Modifier.testTag("booking-edit-include"),
                                )
                            },
                        ),
                    ),
                )
                Spacer(Modifier.height(32.dp))
                Spacer(
                    if (inPlace != null) {
                        Modifier.height(inPlace.bottomInset)
                    } else {
                        Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)
                    },
                )
            }
        }
    }
}

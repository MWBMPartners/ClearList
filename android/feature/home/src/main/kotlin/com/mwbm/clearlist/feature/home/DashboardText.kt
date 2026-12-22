package com.mwbm.clearlist.feature.home

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.featureslogic.HomeCard
import com.mwbm.clearlist.core.featureslogic.HomeCardKind
import com.mwbm.clearlist.core.featureslogic.HomeSection
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.TripText
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

// The words on V2's Home cards (iOS `UtilitiesHomeCardText.swift`).

@Composable
internal fun sectionTitle(section: HomeSection): String =
    stringResource(
        when (section) {
            HomeSection.ATTENTION -> R.string.dashboard_section_attention
            HomeSection.TODAY -> R.string.dashboard_section_today
            HomeSection.PINNED -> R.string.dashboard_section_pinned
            HomeSection.PLANS -> R.string.dashboard_section_plans
            HomeSection.SUGGESTIONS -> R.string.dashboard_section_suggestions
        },
    )

/** What the kind is called where it can be turned back on. */
@Composable
internal fun kindName(kind: HomeCardKind): String =
    stringResource(
        when (kind) {
            HomeCardKind.CANCEL_BY -> R.string.dashboard_kind_cancel_by
            HomeCardKind.UNASSIGNED -> R.string.dashboard_kind_unassigned
            HomeCardKind.MEAL_TODAY -> R.string.dashboard_kind_meal_today
            HomeCardKind.PROJECT -> R.string.dashboard_kind_project
            HomeCardKind.MEAL_PLAN -> R.string.dashboard_kind_meal_plan
            HomeCardKind.MEAL_PREP -> R.string.dashboard_kind_meal_prep
            HomeCardKind.CLASH -> R.string.dashboard_kind_clash
            HomeCardKind.OVERDUE -> R.string.dashboard_kind_overdue
            HomeCardKind.APPROVALS -> R.string.dashboard_kind_approvals
            HomeCardKind.INBOX -> R.string.dashboard_kind_inbox
            HomeCardKind.OVER_BUDGET -> R.string.dashboard_kind_over_budget
            HomeCardKind.NEXT_PLAN -> R.string.dashboard_kind_next_plan
            HomeCardKind.EVENT_TODAY -> R.string.dashboard_kind_event_today
            HomeCardKind.DUE_TODAY -> R.string.dashboard_kind_due_today
            HomeCardKind.YOURS -> R.string.dashboard_kind_yours
            HomeCardKind.PINNED -> R.string.dashboard_kind_pinned
            HomeCardKind.RECENT -> R.string.dashboard_kind_recent
            HomeCardKind.TRIP -> R.string.dashboard_kind_trip
            HomeCardKind.EVENT -> R.string.dashboard_kind_event
            HomeCardKind.PACKING -> R.string.dashboard_kind_packing
            HomeCardKind.LOW_STOCK -> R.string.dashboard_kind_low_stock
            HomeCardKind.COOK_AGAIN -> R.string.dashboard_kind_cook_again
        },
    )

@Composable
internal fun kindWhy(kind: HomeCardKind): String =
    stringResource(
        when (kind) {
            HomeCardKind.CANCEL_BY -> R.string.dashboard_why_cancel_by
            HomeCardKind.UNASSIGNED -> R.string.dashboard_why_unassigned
            HomeCardKind.MEAL_TODAY -> R.string.dashboard_why_meal_today
            HomeCardKind.PROJECT -> R.string.dashboard_why_project
            HomeCardKind.MEAL_PLAN -> R.string.dashboard_why_meal_plan
            HomeCardKind.MEAL_PREP -> R.string.dashboard_why_meal_prep
            HomeCardKind.CLASH -> R.string.dashboard_why_clash
            HomeCardKind.OVERDUE -> R.string.dashboard_why_overdue
            HomeCardKind.APPROVALS -> R.string.dashboard_why_approvals
            HomeCardKind.INBOX -> R.string.dashboard_why_inbox
            HomeCardKind.OVER_BUDGET -> R.string.dashboard_why_over_budget
            HomeCardKind.NEXT_PLAN -> R.string.dashboard_why_next_plan
            HomeCardKind.EVENT_TODAY -> R.string.dashboard_why_event_today
            HomeCardKind.DUE_TODAY -> R.string.dashboard_why_due_today
            HomeCardKind.YOURS -> R.string.dashboard_why_yours
            HomeCardKind.PINNED -> R.string.dashboard_why_pinned
            HomeCardKind.RECENT -> R.string.dashboard_why_recent
            HomeCardKind.TRIP -> R.string.dashboard_why_trip
            HomeCardKind.EVENT -> R.string.dashboard_why_event
            HomeCardKind.PACKING -> R.string.dashboard_why_packing
            HomeCardKind.LOW_STOCK -> R.string.dashboard_why_low_stock
            HomeCardKind.COOK_AGAIN -> R.string.dashboard_why_cook_again
        },
    )

internal fun kindSymbol(kind: HomeCardKind): String =
    when (kind) {
        HomeCardKind.CANCEL_BY -> "clock.badge.exclamationmark"
        HomeCardKind.UNASSIGNED -> "person.2"
        HomeCardKind.MEAL_TODAY -> "fork.knife"
        HomeCardKind.PROJECT -> "checklist"
        HomeCardKind.MEAL_PLAN -> "fork.knife"
        HomeCardKind.MEAL_PREP -> "cart"
        HomeCardKind.CLASH -> "exclamationmark.triangle"
        HomeCardKind.OVERDUE -> "clock.badge.exclamationmark"
        HomeCardKind.APPROVALS -> "checkmark.seal"
        HomeCardKind.INBOX -> "tray"
        HomeCardKind.OVER_BUDGET -> "chart.line.uptrend.xyaxis"
        HomeCardKind.NEXT_PLAN -> "arrow.right.circle"
        HomeCardKind.EVENT_TODAY, HomeCardKind.EVENT -> "calendar"
        HomeCardKind.DUE_TODAY -> "clock"
        HomeCardKind.YOURS -> "person.crop.circle"
        HomeCardKind.PINNED, HomeCardKind.RECENT -> "list.bullet"
        HomeCardKind.TRIP -> "airplane"
        HomeCardKind.PACKING -> "suitcase"
        HomeCardKind.LOW_STOCK -> "cart"
        HomeCardKind.COOK_AGAIN -> "frying.pan"
    }

/** Purchase history keeps names in lower case. */
internal fun capitalised(
    name: String,
    locale: Locale = Locale.getDefault(),
): String = name.take(1).uppercase(locale) + name.drop(1)

@Composable
internal fun cardTitle(card: HomeCard): String {
    val count = card.count ?: 0
    return when (card.kind) {
        HomeCardKind.CANCEL_BY -> stringResource(R.string.dashboard_decide_about, card.name)
        HomeCardKind.UNASSIGNED -> pluralStringResource(R.plurals.dashboard_unassigned, count, count)
        HomeCardKind.MEAL_PREP -> stringResource(R.string.dashboard_shop_tomorrow)
        HomeCardKind.CLASH -> stringResource(R.string.dashboard_overlaps, card.name, card.otherName.orEmpty())
        HomeCardKind.APPROVALS -> pluralStringResource(R.plurals.dashboard_approvals, count, count)
        HomeCardKind.INBOX -> pluralStringResource(R.plurals.dashboard_inbox, count, count)
        HomeCardKind.PACKING -> stringResource(R.string.dashboard_pack_for, card.name)
        HomeCardKind.LOW_STOCK -> stringResource(R.string.dashboard_running_low, capitalised(card.name))
        HomeCardKind.COOK_AGAIN -> stringResource(R.string.dashboard_cook_again, card.name)
        else -> card.name
    }
}

/** The line under the title; a next plan's time is drawn before it. */
@Composable
internal fun cardDetail(
    card: HomeCard,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val days = card.days ?: 0
    val count = card.count ?: 0
    val other = card.otherName.orEmpty()
    return when (card.kind) {
        HomeCardKind.CANCEL_BY -> stringResource(R.string.dashboard_detail_join, cancelBy(card.cancelBy, now), other)
        HomeCardKind.UNASSIGNED -> stringResource(R.string.dashboard_due_soon, card.name)
        HomeCardKind.MEAL_TODAY -> stringResource(R.string.dashboard_detail_join, mealSlot(card.slot), other)
        HomeCardKind.MEAL_PREP -> stringResource(R.string.dashboard_still_to_tick, count, card.name)
        HomeCardKind.PROJECT, HomeCardKind.MEAL_PLAN -> planDetail(card, lead = null)
        HomeCardKind.CLASH -> inDays(days)
        HomeCardKind.OVERDUE -> stringResource(R.string.dashboard_detail_join, other, overdue(card.date, now, zone))
        HomeCardKind.APPROVALS -> card.name
        HomeCardKind.INBOX -> stringResource(R.string.dashboard_smart_inbox)
        HomeCardKind.OVER_BUDGET -> stringResource(R.string.dashboard_over_budget)
        HomeCardKind.NEXT_PLAN -> other
        HomeCardKind.EVENT_TODAY -> stringResource(R.string.dashboard_today)
        HomeCardKind.DUE_TODAY -> stringResource(R.string.dashboard_due_today, other)
        HomeCardKind.YOURS -> stringResource(R.string.dashboard_for_you, count)
        HomeCardKind.PINNED, HomeCardKind.RECENT -> ""
        HomeCardKind.TRIP -> planDetail(card, if (days < 0) stringResource(R.string.dashboard_under_way) else starts(days))
        HomeCardKind.EVENT -> planDetail(card, inDays(days))
        HomeCardKind.PACKING -> stringResource(R.string.dashboard_packing, count, starts(days))
        HomeCardKind.LOW_STOCK -> stringResource(R.string.dashboard_usual_pattern)
        HomeCardKind.COOK_AGAIN -> stringResource(R.string.dashboard_last_cooked, Kitchen.age(days))
    }
}

/** A plan's "when · done of total", then its next step on a second line. What it has none of, it doesn't say. */
@Composable
private fun planDetail(
    card: HomeCard,
    lead: String?,
): String {
    val total = card.total ?: 0
    val progress = if (total > 0) stringResource(R.string.dashboard_progress, card.done ?: 0, total) else null
    val first =
        if (lead != null && progress != null) stringResource(R.string.dashboard_detail_join, lead, progress) else lead ?: progress
    return listOfNotNull(first, nextStep(card)).joinToString("\n")
}

/** The trip hub's kinds (`TripHubStep`), in its words, or the next item. */
@Composable
private fun nextStep(card: HomeCard): String? {
    val name = card.stepName
    return when (card.step) {
        "item", "nextPlan" -> name?.let { stringResource(R.string.dashboard_next, it) }
        "decideCancellation" -> stringResource(R.string.dashboard_next_decide, name ?: stringResource(R.string.dashboard_this_booking))
        "completeBooking" -> stringResource(R.string.dashboard_next_finish, name ?: stringResource(R.string.dashboard_this_booking))
        "fixOverlap" -> stringResource(R.string.dashboard_next_overlap)
        "addPlan" -> stringResource(R.string.dashboard_next_add_plan)
        "pack" -> stringResource(R.string.dashboard_next_pack)
        "addDates" -> stringResource(R.string.dashboard_next_add_dates)
        else -> null
    }
}

/** A stored cancel-by in the trip hub's words: an assumed zone says so. */
@Composable
private fun cancelBy(
    stored: String?,
    now: Instant,
): String {
    val parsed = StoredCancelBy.parse(stored) ?: return ""
    val by = parsed.by
    val moment = listOfNotNull(TripText.headerDate(by.date), by.time).joinToString(", ")
    val city = by.zone.substringAfterLast('/').replace('_', ' ')
    val zoned = if (parsed.zoneAssumed) R.string.dashboard_cancel_zone_assumed else R.string.dashboard_cancel_zone
    val text = stringResource(zoned, moment, city)
    val mention = by.mention(now.epochSecond)
    return when (mention.level) {
        "passed" -> stringResource(R.string.dashboard_cancel_passed, text)
        "today" -> stringResource(R.string.dashboard_cancel_today, text)
        "soon", "coming" ->
            if (mention.daysLeft == 1) {
                stringResource(R.string.dashboard_cancel_one_day, text)
            } else {
                stringResource(R.string.dashboard_cancel_days, text, mention.daysLeft)
            }
        else -> stringResource(R.string.dashboard_cancel, text)
    }
}

@Composable
private fun mealSlot(slot: Int?): String =
    stringResource(
        when (slot) {
            0 -> R.string.dashboard_breakfast
            1 -> R.string.dashboard_lunch
            2 -> R.string.dashboard_dinner
            3 -> R.string.dashboard_snack
            else -> R.string.dashboard_meal
        },
    )

/** A next plan's time of day, in the device's clock. */
@Composable
internal fun cardTime(card: HomeCard): String? {
    val date = card.date?.takeIf { card.kind == HomeCardKind.NEXT_PLAN } ?: return null
    return DateFormat.getTimeFormat(LocalContext.current).format(Date.from(date))
}

@Composable
private fun inDays(days: Int): String =
    when {
        days < 1 -> stringResource(R.string.dashboard_today)
        days == 1 -> stringResource(R.string.dashboard_tomorrow)
        else -> stringResource(R.string.dashboard_in_days, days)
    }

@Composable
private fun starts(days: Int): String =
    when {
        days < 1 -> stringResource(R.string.dashboard_starts_today)
        days == 1 -> stringResource(R.string.dashboard_starts_tomorrow)
        else -> stringResource(R.string.dashboard_starts_in_days, days)
    }

@Composable
private fun overdue(
    due: Instant?,
    now: Instant,
    zone: ZoneId,
): String {
    val days = due?.let { ChronoUnit.DAYS.between(it.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate()).toInt() } ?: 0
    return if (days <= 1) stringResource(R.string.dashboard_due_yesterday) else stringResource(R.string.dashboard_due_days_ago, days)
}

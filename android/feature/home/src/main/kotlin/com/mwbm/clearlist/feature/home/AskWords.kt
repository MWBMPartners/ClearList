package com.mwbm.clearlist.feature.home

import android.content.Context
import android.text.format.DateFormat
import com.mwbm.clearlist.core.featureslogic.AskDate
import com.mwbm.clearlist.core.featureslogic.AskDay
import com.mwbm.clearlist.core.featureslogic.AskMoment
import com.mwbm.clearlist.core.featureslogic.AskNames
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskTime
import com.mwbm.clearlist.core.featureslogic.AskWord
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Ask ClearList's words as the person reads them: each [AskText] from its string, with days, times and names written out.

internal fun askString(
    context: Context,
    text: AskText,
): String {
    val args = text.args.map { askArgument(context, it) }
    if (text.word == AskWord.PLAIN) return args.first().toString()
    val id = askResource(text.word)
    val resources = context.resources
    return if (resources.getResourceTypeName(id) == "plurals") {
        resources.getQuantityString(id, args.first() as Int, *args.toTypedArray())
    } else {
        resources.getString(id, *args.toTypedArray())
    }
}

private fun askArgument(
    context: Context,
    value: Any,
): Any =
    when (value) {
        is Int, is String -> value
        is AskText -> askString(context, value)
        is AskDay -> askDay(context, value.wire, value.long)
        is AskTime -> askTime(context, value.wire)
        is AskMoment -> askMoment(context, value.instant, value.withTime)
        is AskDate -> format(context, "dMMMMyyyy", Date.from(value.instant), TimeZone.getTimeZone(ZoneId.systemDefault()))
        is AskNames -> askNames(context, if (value.quoted) value.names.map { context.getString(R.string.ask_quoted, it) } else value.names)
        is List<*> -> askNames(context, value.map { askArgument(context, checkNotNull(it)) as String })
        else -> value.toString()
    }

/** "A, B and C". */
internal fun askNames(
    context: Context,
    names: List<String>,
): String =
    if (names.size < 2) {
        names.joinToString("")
    } else {
        context.getString(R.string.ask_list_and, names.dropLast(1).joinToString(", "), names.last())
    }

private fun locale(context: Context): Locale = context.resources.configuration.locales[0]

private fun format(
    context: Context,
    skeleton: String,
    date: Date,
    zone: TimeZone,
): String {
    val locale = locale(context)
    return java.text
        .SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        .apply { timeZone = zone }
        .format(date)
}

/** A wire day, "yyyy-MM-dd", as the person writes it; the text as it came when it isn't one. */
internal fun askDay(
    context: Context,
    wire: String,
    long: Boolean = false,
): String {
    val day =
        try {
            LocalDate.parse(wire)
        } catch (_: DateTimeParseException) {
            return wire
        }
    // A wall-clock value: read and shown in UTC, so no zone can move it.
    val date = Date.from(day.atStartOfDay().toInstant(ZoneOffset.UTC))
    return format(context, if (long) "EEEEdMMMM" else "dMMMyyyy", date, TimeZone.getTimeZone("UTC"))
}

/** A wire time, "HH:mm", on the device's 12- or 24-hour clock. */
internal fun askTime(
    context: Context,
    wire: String,
): String {
    val time =
        try {
            LocalTime.parse(wire)
        } catch (_: DateTimeParseException) {
            return wire
        }
    val date = Date.from(time.atDate(LocalDate.of(2000, 1, 1)).toInstant(ZoneOffset.UTC))
    return format(context, if (DateFormat.is24HourFormat(context)) "Hm" else "hm", date, TimeZone.getTimeZone("UTC"))
}

private fun askMoment(
    context: Context,
    instant: Instant,
    withTime: Boolean,
): String {
    val zone = TimeZone.getTimeZone(ZoneId.systemDefault())
    val time =
        if (!withTime) {
            ""
        } else if (DateFormat.is24HourFormat(context)) {
            "Hm"
        } else {
            "hm"
        }
    return format(context, "dMMMyyyy$time", Date.from(instant), zone)
}

private fun askResource(word: AskWord): Int =
    when (word) {
        AskWord.PLAIN -> error("shown as it is")
        AskWord.FAIL_UNREACHABLE -> R.string.ask_fail_unreachable
        AskWord.FAIL_SIGNED_OUT -> R.string.ask_fail_signed_out
        AskWord.FAIL_UNAVAILABLE -> R.string.ask_fail_unavailable
        AskWord.FAIL_CONSENT -> R.string.ask_fail_consent
        AskWord.FAIL_ACCOUNT -> R.string.ask_fail_account
        AskWord.FAIL_NOT_FOUND -> R.string.ask_fail_not_found
        AskWord.FAIL_APPROVAL_EXPIRED -> R.string.ask_fail_approval_expired
        AskWord.FAIL_UNDO_EXPIRED -> R.string.ask_fail_undo_expired
        AskWord.FAIL_IN_PROGRESS -> R.string.ask_fail_in_progress
        AskWord.FAIL_ALREADY_ANSWERED -> R.string.ask_fail_already_answered
        AskWord.FAIL_TOO_LARGE -> R.string.ask_fail_too_large
        AskWord.FAIL_LIST_NOT_PICKED -> R.string.ask_fail_list_not_picked
        AskWord.FAIL_CANNOT_SEND -> R.string.ask_fail_cannot_send
        AskWord.FAIL_NO_ANSWER -> R.string.ask_fail_no_answer
        AskWord.FAIL_LIMIT -> R.string.ask_fail_limit
        AskWord.FAIL_RATE_SECONDS -> R.string.ask_fail_rate_seconds
        AskWord.FAIL_RATE_MOMENT -> R.string.ask_fail_rate_moment
        AskWord.FAIL_PAUSED -> R.string.ask_fail_paused
        AskWord.FAIL_TRY_AGAIN -> R.string.ask_fail_try_again
        AskWord.FAIL_REJECTED -> R.string.ask_fail_rejected
        AskWord.ALREADY_SO_APPROVAL -> R.string.ask_already_so_approval
        AskWord.NOT_FOUND -> R.string.ask_step_not_found
        AskWord.READ_ONLY -> R.string.ask_step_read_only
        AskWord.REFUSED -> R.string.ask_step_refused
        AskWord.DATES -> R.string.ask_step_dates
        AskWord.NEEDS_APP -> R.string.ask_step_needs_app
        AskWord.NOT_APPLIED -> R.string.ask_step_not_applied
        AskWord.UNDONE -> R.string.ask_undone
        AskWord.PARTLY_UNDONE_SERVER -> R.plurals.ask_partly_server
        AskWord.CHANGED_SINCE -> R.string.ask_changed_since
        AskWord.UNDO_REFUSED -> R.string.ask_undo_refused
        AskWord.GONE -> R.string.ask_gone
        AskWord.DONE -> R.string.ask_done
        AskWord.PENDING_ADMIN -> R.string.ask_pending_admin
        AskWord.EDITED -> R.string.ask_edited
        AskWord.CHANGED_SHOWN -> R.string.ask_changed_shown
        AskWord.APPROVAL_RAN_OUT -> R.string.ask_approval_ran_out
        AskWord.ALREADY_DONE -> R.string.ask_already_done
        AskWord.NOTIFICATIONS_OFF_AFTER -> R.string.ask_notifications_off_after
        AskWord.NOTIFICATIONS_OFF -> R.string.ask_notifications_off
        AskWord.ITEMS -> R.plurals.ask_items
        AskWord.ADDED -> R.string.ask_added
        AskWord.LIST_GONE -> R.string.ask_list_gone
        AskWord.NOTHING_ADDED -> R.string.ask_nothing_added
        AskWord.PARTLY_UNDONE -> R.string.ask_partly_undone
        AskWord.VIEW_ONLY_NOW -> R.string.ask_view_only_now
        AskWord.WAITING_ADMIN -> R.string.ask_waiting_admin
        AskWord.TICKED -> R.string.ask_ticked
        AskWord.UNTICKED -> R.string.ask_unticked
        AskWord.TIME_PASSED -> R.string.ask_time_passed
        AskWord.REMINDER_SET -> R.string.ask_reminder_set
        AskWord.SET_ON_LIST -> R.string.ask_set_on_list
        AskWord.CREATED -> R.string.ask_created
        AskWord.NEEDS_NAME -> R.string.ask_needs_name
        AskWord.CREATED_PROJECT -> R.string.ask_created_project
        AskWord.RENAMED -> R.string.ask_renamed
        AskWord.CHANGED_PLACE -> R.string.ask_changed_place
        AskWord.CHANGED_DATES -> R.string.ask_changed_dates
        AskWord.CANT_CHANGE -> R.string.ask_cant_change
        AskWord.GAVE -> R.string.ask_gave
        AskWord.CANT_DO -> R.string.ask_cant_do
        AskWord.MISSING_THING -> R.string.ask_missing_thing
        AskWord.LOOK_AT -> R.string.ask_look_at
        AskWord.OPEN -> R.string.ask_open
        AskWord.NEW_LIST -> R.string.ask_new_list
        AskWord.CREATE_LIST -> R.string.ask_create_list
        AskWord.NEW_PROJECT -> R.string.ask_new_project
        AskWord.NO_NOTE -> R.string.ask_no_note
        AskWord.CREATE_PROJECT -> R.string.ask_create_project
        AskWord.ADD_COUNT_TO -> R.plurals.ask_add_count_to
        AskWord.BULLET -> R.string.ask_bullet
        AskWord.NUMBERED -> R.string.ask_numbered
        AskWord.ADD -> R.string.ask_add
        AskWord.TICK_OFF_QUOTED -> R.string.ask_tick_off_quoted
        AskWord.UNTICK_QUOTED -> R.string.ask_untick_quoted
        AskWord.TICK_OFF -> R.string.ask_tick_off
        AskWord.UNTICK -> R.string.ask_untick
        AskWord.REMINDER_FOR -> R.string.ask_reminder_for
        AskWord.ON_DAY -> R.string.ask_on_day
        AskWord.ON_DAY_AT -> R.string.ask_on_day_at
        AskWord.SET_REMINDER -> R.string.ask_set_reminder
        AskWord.NOW -> R.string.ask_now
        AskWord.NEW_VALUE -> R.string.ask_new_value
        AskWord.CHANGE_NAME -> R.string.ask_change_name
        AskWord.CHANGE_PLACE -> R.string.ask_change_place
        AskWord.CHANGE_FIRST_DAY -> R.string.ask_change_first_day
        AskWord.CHANGE_LAST_DAY -> R.string.ask_change_last_day
        AskWord.CHANGE_NOTE -> R.string.ask_change_note
        AskWord.CHANGE_OTHER -> R.string.ask_change_other
        AskWord.CHANGE -> R.string.ask_change
        AskWord.TRIP_NO_NOTE -> R.string.ask_trip_no_note
        AskWord.RECIPE -> R.string.ask_recipe
        AskWord.REVIEW_RECIPE -> R.string.ask_review_recipe
        AskWord.MEAL -> R.string.ask_meal
        AskWord.MEAL_ON -> R.string.ask_meal_on
        AskWord.RECIPE_NAMED -> R.string.ask_recipe_named
        AskWord.REVIEW_MEAL -> R.string.ask_review_meal
        AskWord.DINNER -> R.string.ask_dinner
        AskWord.DINNER_ON -> R.string.ask_dinner_on
        AskWord.DINNER_ON_AT -> R.string.ask_dinner_on_at
        AskWord.DINNER_FOR -> R.string.ask_dinner_for
        AskWord.DINNER_BUDGET -> R.string.ask_dinner_budget
        AskWord.DINNER_MENU -> R.string.ask_dinner_menu
        AskWord.DINNER_SHOPPING -> R.string.ask_dinner_shopping
        AskWord.DINNER_PREPARATION -> R.string.ask_dinner_preparation
        AskWord.REVIEW_PROJECT -> R.string.ask_review_project
        AskWord.GIVE_TO -> R.string.ask_give_to
        AskWord.SOMEONE -> R.string.ask_someone
        AskWord.ASSIGN -> R.string.ask_assign
        AskWord.FILE -> R.string.ask_file
        AskWord.FILING_UNSUPPORTED -> R.string.ask_filing
        AskWord.UNKNOWN_CHANGE -> R.string.ask_unknown_change
        AskWord.UPDATE_APP -> R.string.ask_update_to_use
        AskWord.SHARED_NOTICE -> R.string.ask_shared_notice
        AskWord.APPROVE -> R.string.ask_approve
        AskWord.STATE_DONE -> R.string.ask_state_done
        AskWord.STATE_NOT_DONE -> R.string.ask_state_not_done
        AskWord.NOBODY -> R.string.ask_nobody
        AskWord.DUE_AT -> R.string.ask_due_at
        AskWord.FIELD_NAME -> R.string.ask_field_name
        AskWord.FIELD_ITEMS -> R.string.ask_field_items
        AskWord.FIELD_SET_TO -> R.string.ask_field_set_to
        AskWord.FIELD_TITLE -> R.string.ask_field_title
        AskWord.FIELD_DAY -> R.string.ask_field_day
        AskWord.FIELD_TIME -> R.string.ask_field_time
        AskWord.FIELD_NEW_VALUE -> R.string.ask_field_new_value
        AskWord.ADD_QUESTION -> R.string.ask_add_question
        AskWord.ADD_INSTEAD -> R.string.ask_add_instead
        AskWord.UNDO -> R.string.ask_undo
        AskWord.NOTHING_LEFT -> R.string.ask_nothing_left
        AskWord.LEFT_ON -> R.string.ask_left_on
        AskWord.AND_MORE -> R.string.ask_and_more
        AskWord.MAKE_DUE -> R.string.ask_make_due
        AskWord.REMIND_ABOUT -> R.string.ask_remind_about
        AskWord.DAY_AT -> R.string.ask_day_at
        AskWord.NOW_DUE -> R.string.ask_now_due
        AskWord.ON_LIST -> R.string.ask_on_list
        AskWord.SET_DUE_DATE -> R.string.ask_set_due_date
        AskWord.SET_REMINDER_BUTTON -> R.string.ask_set_reminder
        AskWord.TICK_OFF_ON -> R.string.ask_tick_off_on
        AskWord.UNTICK_ON -> R.string.ask_untick_on
        AskWord.RECIPE_FOR -> R.string.ask_recipe_for
        AskWord.ROUNDED_KITCHEN -> R.string.ask_rounded_kitchen
        AskWord.ROUNDED_EXACTLY -> R.string.ask_rounded_exactly
        AskWord.MEASURES_DIFFER -> R.string.ask_measures_differ
        AskWord.CONVERTS_TO -> R.string.ask_converts_to
        AskWord.IS_TODAY -> R.string.ask_is_today
        AskWord.UNTIL -> R.string.ask_until
        AskWord.AGO -> R.string.ask_ago
        AskWord.DAYS -> R.plurals.ask_days
        AskWord.WEEKS -> R.plurals.ask_weeks
        AskWord.WEEKS_AND_DAYS -> R.string.ask_weeks_and_days
        AskWord.STARTS_ON -> R.string.ask_starts_on
        AskWord.NO_CLASHES -> R.string.ask_no_clashes
        AskWord.CLASHES -> R.string.ask_clashes
        AskWord.CLASH_ROW -> R.string.ask_clash_row
        AskWord.WHICH_LIST -> R.string.ask_which_list
        AskWord.WHICH_DAY -> R.string.ask_which_day
        AskWord.ONE_OR_MORE -> R.string.ask_one_or_more
        AskWord.WHICH_ITEM -> R.string.ask_which_item
        AskWord.WHICH_ONE -> R.string.ask_which_one
        AskWord.CHOICE_ON_LIST -> R.string.ask_choice_on_list
        AskWord.OPEN_NAMED -> R.string.ask_open_named
        AskWord.GO_TO_LISTS -> R.string.ask_go_to_lists
        AskWord.GO_TO_GROUPS -> R.string.ask_go_to_groups
        AskWord.SHARE_NAMED -> R.string.ask_share_named
        AskWord.BALANCES_FOR -> R.string.ask_balances_for
        AskWord.ALREADY_SO -> R.string.ask_already_so
        AskWord.NOT_UNDERSTOOD -> R.string.ask_not_understood
        AskWord.RECIPE_NOT_ON_LIST -> R.string.ask_recipe_not_on_list
        AskWord.NOTHING_ASSIGNED -> R.string.ask_nothing_assigned
        AskWord.ASSIGNED_TO_YOU -> R.string.ask_assigned_to_you
        AskWord.NOTHING_OVERDUE -> R.string.ask_nothing_overdue
        AskWord.OVERDUE -> R.string.ask_overdue
        AskWord.NOTHING_DUE -> R.string.ask_nothing_due
        AskWord.DUE -> R.string.ask_due
        AskWord.DAY_RANGE -> R.string.ask_day_range
        AskWord.DUE_ROW -> R.string.ask_due_row
        AskWord.DUE_ROW_WHEN -> R.string.ask_due_row_when
        AskWord.ADD_AS_ITEM -> R.string.ask_add_as_item
        AskWord.OPENED -> R.string.ask_opened
        AskWord.REFUSE_DELETE -> R.string.ask_refuse_delete
        AskWord.REFUSE_SHARE -> R.string.ask_refuse_share
        AskWord.REFUSE_INVITE -> R.string.ask_refuse_invite
        AskWord.REFUSE_PAY -> R.string.ask_refuse_pay
        AskWord.REFUSE_MESSAGE -> R.string.ask_refuse_message
        AskWord.REFUSE_READ_ONLY -> R.string.ask_refuse_read_only
        AskWord.RECEIPTS_OPENED -> R.string.ask_receipts_opened
        AskWord.RECEIPTS_NONE -> R.string.ask_receipts_none
        AskWord.RECEIPTS_COUNT -> R.plurals.ask_receipts_count
        AskWord.RECEIPTS_SPENT -> R.string.ask_receipts_spent
        AskWord.RECEIPTS_BOUGHT -> R.string.ask_receipts_bought
        AskWord.RECEIPTS_AT -> R.string.ask_receipts_at
        AskWord.RECEIPTS_ON -> R.string.ask_receipts_on
        AskWord.RECEIPTS_FOR -> R.string.ask_receipts_for
        AskWord.RECEIPTS_WHEN -> R.string.ask_receipts_when
        AskWord.RECEIPTS_ON_ONE -> R.string.ask_receipts_on_one
        AskWord.RECEIPTS_ADDED_UP -> R.plurals.ask_receipts_added_up
        AskWord.RECEIPTS_FROM -> R.plurals.ask_receipts_from
        AskWord.RECEIPTS_QUANTITY -> R.string.ask_receipts_quantity
        AskWord.RECEIPTS_SUBTOTAL -> R.string.ask_receipts_subtotal
        AskWord.RECEIPTS_TAX -> R.string.ask_receipts_tax
        AskWord.RECEIPTS_TOTAL -> R.string.ask_receipts_total
        AskWord.RECEIPTS_PAID -> R.string.ask_receipts_paid
        AskWord.RECEIPTS_ADDRESS -> R.string.ask_receipts_address
        AskWord.RECEIPTS_NOTES -> R.string.ask_receipts_notes
        AskWord.RECEIPTS_SHOP_DAY -> R.string.ask_receipts_shop_day
        AskWord.RECEIPTS_PRICE -> R.string.ask_receipts_price
        AskWord.RECEIPTS_LAST_BOUGHT -> R.string.ask_receipts_last_bought
        AskWord.RECEIPTS_IT_COST -> R.string.ask_receipts_it_cost
        AskWord.OPEN_RECEIPTS -> R.string.ask_open_receipts
        AskWord.OPEN_RECEIPT -> R.string.ask_open_receipt
        AskWord.BOOKING_NOW_ON -> R.string.ask_booking_now_on
        AskWord.BOOKING_OTHERS_SEE -> R.string.ask_booking_others_see
        AskWord.BOOKING_OTHERS_SEE_WITH -> R.string.ask_booking_others_see_with
        AskWord.BOOKING_OTHERS_STOP -> R.string.ask_booking_others_stop
        AskWord.BOOKING_MOVE -> R.string.ask_booking_move
        AskWord.BOOKING_FROM -> R.string.ask_booking_from
        AskWord.BOOKING_TO -> R.string.ask_booking_to
        AskWord.BOOKING_SHARED -> R.string.ask_booking_shared
        AskWord.BOOKING_TITLE -> R.string.ask_booking_title
        AskWord.BOOKING_THE_TRIP -> R.string.ask_booking_the_trip
        AskWord.BOOKING_WHICH -> R.string.ask_booking_which
        AskWord.BOOKING_REFERENCE -> R.string.ask_booking_reference
        AskWord.BOOKING_NOTE -> R.string.ask_booking_note
        AskWord.BOOKING_PRICE -> R.string.ask_booking_price
        AskWord.BOOKING_LINK -> R.string.ask_booking_link
        AskWord.BOOKING_DETAILS -> R.string.ask_booking_details
        AskWord.BOOKING_TIMES -> R.string.ask_booking_times
        AskWord.BOOKING_PLACE -> R.string.ask_booking_place
        AskWord.BOOKING_CANCEL_BY -> R.string.ask_booking_cancel_by
        AskWord.BOOKING_REMINDER -> R.string.ask_booking_reminder
        AskWord.BOOKING_RECIPE -> R.string.ask_booking_recipe
        AskWord.BOOKING_PERSON -> R.string.ask_booking_person
        AskWord.BOOKING_MOVED -> R.string.ask_booking_moved
        AskWord.BOOKING_MOVED_NO_DAY -> R.string.ask_booking_moved_no_day
        AskWord.SAVED_RECIPE -> R.string.ask_saved_recipe
        AskWord.ADDED_TO -> R.string.ask_added_to
        AskWord.SAVED -> R.string.ask_saved
    }

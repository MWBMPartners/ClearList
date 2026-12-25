package com.mwbm.clearlist.core.featureslogic

/**
 * Ask ClearList's words, named rather than written, so the rules and the session can be tested without resources. The screens
 * turn each into its string (feature/home `AskWords`); the English is iOS's, in ServicesAskActions.swift,
 * ServicesAskCommands.swift, ServicesAskSession.swift and UtilitiesAskCards.swift.
 */
public enum class AskWord {
    // Something of the person's, or the server's, shown as it is.
    PLAIN,

    // Why a call didn't go through (§17.6).
    FAIL_UNREACHABLE,
    FAIL_SIGNED_OUT,
    FAIL_UNAVAILABLE,
    FAIL_CONSENT,
    FAIL_ACCOUNT,
    FAIL_NOT_FOUND,
    FAIL_APPROVAL_EXPIRED,
    FAIL_UNDO_EXPIRED,
    FAIL_IN_PROGRESS,
    FAIL_ALREADY_ANSWERED,
    FAIL_TOO_LARGE,
    FAIL_LIST_NOT_PICKED,
    FAIL_CANNOT_SEND,
    FAIL_NO_ANSWER,
    FAIL_LIMIT,
    FAIL_RATE_SECONDS,
    FAIL_RATE_MOMENT,
    FAIL_PAUSED,
    FAIL_TRY_AGAIN,
    FAIL_REJECTED,

    // What the server said about an approval or an undo.
    ALREADY_SO_APPROVAL,
    NOT_FOUND,
    READ_ONLY,
    REFUSED,
    DATES,
    NEEDS_APP,
    NOT_APPLIED,
    UNDONE,
    PARTLY_UNDONE_SERVER,
    CHANGED_SINCE,
    UNDO_REFUSED,
    GONE,

    // A card's own notes.
    DONE,
    PENDING_ADMIN,
    EDITED,
    CHANGED_SHOWN,
    APPROVAL_RAN_OUT,
    ALREADY_DONE,
    NOTIFICATIONS_OFF_AFTER,
    NOTIFICATIONS_OFF,

    // Changes made on this device.
    ITEMS,
    ADDED,
    LIST_GONE,
    NOTHING_ADDED,
    PARTLY_UNDONE,
    VIEW_ONLY_NOW,
    WAITING_ADMIN,
    TICKED,
    UNTICKED,
    TIME_PASSED,
    REMINDER_SET,
    SET_ON_LIST,
    CREATED,
    NEEDS_NAME,
    CREATED_PROJECT,
    RENAMED,
    CHANGED_PLACE,
    CHANGED_DATES,
    CANT_CHANGE,
    GAVE,
    CANT_DO,

    // What a proposal would change.
    MISSING_THING,
    LOOK_AT,
    OPEN,
    NEW_LIST,
    CREATE_LIST,
    NEW_PROJECT,
    NO_NOTE,
    CREATE_PROJECT,
    ADD_COUNT_TO,
    BULLET,
    NUMBERED,
    ADD,
    TICK_OFF_QUOTED,
    UNTICK_QUOTED,
    TICK_OFF,
    UNTICK,
    REMINDER_FOR,
    ON_DAY,
    ON_DAY_AT,
    SET_REMINDER,
    NOW,
    NEW_VALUE,
    CHANGE_NAME,
    CHANGE_PLACE,
    CHANGE_FIRST_DAY,
    CHANGE_LAST_DAY,
    CHANGE_NOTE,
    CHANGE_OTHER,
    CHANGE,
    TRIP_NO_NOTE,
    RECIPE,
    REVIEW_RECIPE,
    MEAL,
    MEAL_ON,
    RECIPE_NAMED,
    REVIEW_MEAL,
    DINNER,
    DINNER_ON,
    DINNER_ON_AT,
    DINNER_FOR,
    DINNER_BUDGET,
    DINNER_MENU,
    DINNER_SHOPPING,
    DINNER_PREPARATION,
    REVIEW_PROJECT,
    GIVE_TO,
    SOMEONE,
    ASSIGN,
    FILE,
    FILING_UNSUPPORTED,
    UNKNOWN_CHANGE,
    UPDATE_APP,
    SHARED_NOTICE,
    APPROVE,
    STATE_DONE,
    STATE_NOT_DONE,
    NOBODY,
    DUE_AT,

    // The fields a person can edit.
    FIELD_NAME,
    FIELD_ITEMS,
    FIELD_SET_TO,
    FIELD_TITLE,
    FIELD_DAY,
    FIELD_TIME,
    FIELD_NEW_VALUE,

    // Commands understood on the device.
    ADD_QUESTION,
    ADD_INSTEAD,
    UNDO,
    NOTHING_LEFT,
    LEFT_ON,
    AND_MORE,
    MAKE_DUE,
    REMIND_ABOUT,
    DAY_AT,
    NOW_DUE,
    ON_LIST,
    SET_DUE_DATE,
    SET_REMINDER_BUTTON,
    TICK_OFF_ON,
    UNTICK_ON,
    RECIPE_FOR,
    ROUNDED_KITCHEN,
    ROUNDED_EXACTLY,
    MEASURES_DIFFER,
    CONVERTS_TO,
    IS_TODAY,
    UNTIL,
    AGO,
    DAYS,
    WEEKS,
    WEEKS_AND_DAYS,
    STARTS_ON,
    NO_CLASHES,
    CLASHES,
    CLASH_ROW,
    WHICH_LIST,
    WHICH_DAY,
    ONE_OR_MORE,
    WHICH_ITEM,
    WHICH_ONE,
    CHOICE_ON_LIST,
    OPEN_NAMED,
    GO_TO_LISTS,
    GO_TO_GROUPS,
    SHARE_NAMED,
    BALANCES_FOR,
    ALREADY_SO,
    NOT_UNDERSTOOD,
    RECIPE_NOT_ON_LIST,
    NOTHING_ASSIGNED,
    ASSIGNED_TO_YOU,
    NOTHING_OVERDUE,
    OVERDUE,
    NOTHING_DUE,
    DUE,
    DAY_RANGE,
    DUE_ROW,
    DUE_ROW_WHEN,
    ADD_AS_ITEM,
    OPENED,
    REFUSE_DELETE,
    REFUSE_SHARE,
    REFUSE_INVITE,
    REFUSE_PAY,
    REFUSE_MESSAGE,
    REFUSE_READ_ONLY,

    // Answers from the receipts on this device.
    RECEIPTS_OPENED,
    RECEIPTS_NONE,
    RECEIPTS_COUNT,
    RECEIPTS_SPENT,
    RECEIPTS_BOUGHT,
    RECEIPTS_AT,
    RECEIPTS_ON,
    RECEIPTS_FOR,
    RECEIPTS_WHEN,
    RECEIPTS_ON_ONE,
    RECEIPTS_ADDED_UP,
    RECEIPTS_FROM,
    RECEIPTS_QUANTITY,
    RECEIPTS_SUBTOTAL,
    RECEIPTS_TAX,
    RECEIPTS_TOTAL,
    RECEIPTS_PAID,
    RECEIPTS_ADDRESS,
    RECEIPTS_NOTES,
    RECEIPTS_SHOP_DAY,
    RECEIPTS_PRICE,
    RECEIPTS_LAST_BOUGHT,
    RECEIPTS_IT_COST,
    OPEN_RECEIPTS,
    OPEN_RECEIPT,

    // Moving a booking into a trip.
    BOOKING_NOW_ON,
    BOOKING_OTHERS_SEE,
    BOOKING_OTHERS_SEE_WITH,
    BOOKING_OTHERS_STOP,
    BOOKING_MOVE,
    BOOKING_FROM,
    BOOKING_TO,
    BOOKING_SHARED,
    BOOKING_TITLE,
    BOOKING_THE_TRIP,
    BOOKING_WHICH,
    BOOKING_REFERENCE,
    BOOKING_NOTE,
    BOOKING_PRICE,
    BOOKING_LINK,
    BOOKING_DETAILS,
    BOOKING_TIMES,
    BOOKING_PLACE,
    BOOKING_CANCEL_BY,
    BOOKING_REMINDER,
    BOOKING_RECIPE,
    BOOKING_PERSON,
    BOOKING_MOVED,
    BOOKING_MOVED_NO_DAY,

    // What was saved from a card's review.
    SAVED_RECIPE,
    ADDED_TO,
    SAVED,
}

/** A day on the wire, "yyyy-MM-dd", to be shown as the person writes it. */
public data class AskDay(
    val wire: String,
    /** With the weekday and the month in full, as a command's card says it. */
    val long: Boolean = false,
)

/** A time on the wire, "HH:mm". */
public data class AskTime(
    val wire: String,
)

/** A moment on this device, shown as a date, with its time or without. */
public data class AskMoment(
    val instant: java.time.Instant,
    val withTime: Boolean = true,
)

/** A day shown in full without its weekday, "5 December 2026", as a receipt is named. */
public data class AskDate(
    val instant: java.time.Instant,
)

/** Names said together: "A, B and C", each in quotes when [quoted]. */
public data class AskNames(
    val names: List<String>,
    val quoted: Boolean = false,
)

/**
 * A word with what goes in it: a [String], an [Int], another [AskText], [AskDay], [AskTime], [AskMoment] or [AskNames]. A word
 * that counts takes the count first.
 */
public data class AskText(
    val word: AskWord,
    val args: List<Any> = emptyList(),
) {
    public companion object {
        public fun of(
            word: AskWord,
            vararg args: Any,
        ): AskText = AskText(word, args.toList())

        public fun plain(value: Any): AskText = AskText(AskWord.PLAIN, listOf(value))
    }
}

package com.mwbm.clearlist.core.common

import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.Place
import java.text.BreakIterator
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * What the server's columns accept: CHECK constraints on text and numeric(10,2)
 * money. Values are brought into range at the sync boundary, so local == server
 * and a push can never be rejected (and retried) forever.
 * Mirrors iOS `ServerBounds` (`ServicesSharedListItemMerge.swift`).
 */
public object ServerBounds {
    public const val NAME_LENGTH: Int = 1000
    public const val NOTES_LENGTH: Int = 10_000
    public const val DISPLAY_NAME_LENGTH: Int = 200
    public const val MAX_AMOUNT: Double = 99_999_999.99

    /**
     * `list_items.link`'s CHECK (20261107120000): at most 2048 characters (iOS `ServerBounds.linkLength`,
     * ServicesSharedListItemMerge.swift:22).
     */
    public const val LINK_LENGTH: Int = 2048

    /**
     * Latest instant stored as whole seconds: 9999-12-31T23:59:59Z, the last
     * date a four-digit ISO 8601 year (and so the server's parser) accepts.
     */
    public const val LATEST_EPOCH_SECOND: Long = 253_402_300_799L

    /**
     * A link the server's CHECK accepts, unchanged, else null (iOS `ServerBounds.link`, ServicesSharedListItemMerge.swift:24-37):
     * it starts with "https://", has at most [LINK_LENGTH] Unicode scalars (Postgres `char_length`), and no whitespace,
     * control, zero-width character (set S, [LinkUrl.isRefused]) or backslash. Counted and checked code point by code
     * point, with no regex. A link is dropped, never cut: a cut URL is a different, broken page.
     */
    public fun link(value: String?): String? {
        if (value == null || !value.startsWith("https://")) return null
        var count = 0
        var index = 0
        while (index < value.length) {
            val scalar = value.codePointAt(index)
            count++
            if (count > LINK_LENGTH || scalar == '\\'.code || LinkUrl.isRefused(scalar)) return null
            index += Character.charCount(scalar)
        }
        return value
    }

    /** `list_items.meal`'s and `meal_shopping`'s CHECKs (20261226100000), in Unicode scalars. */
    public const val MEAL_LENGTH: Int = 1000
    public const val MEAL_SHOPPING_LENGTH: Int = 10_000

    /**
     * The text of either unchanged, whether or not this version can read it, or null when it is empty or longer than [limit].
     * Never cut: part of a JSON value is no value (iOS `ServerBounds.stored`).
     */
    public fun stored(
        value: String?,
        limit: Int,
    ): String? = value?.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= limit }

    /** `grocery_lists.stay_draft`'s CHECK (20261228100000), in Unicode scalars. */
    public const val STAY_DRAFT_LENGTH: Int = 16_000

    /** `grocery_lists.purpose`'s CHECK (20270101100000): 1-280 characters. */
    public const val PURPOSE_LENGTH: Int = 280

    private val CANCEL_BY = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}( [0-9]{2}:[0-9]{2})? [A-Za-z0-9_+/-]{1,64}( assumed)?")

    /**
     * `list_items.cancel_by` (20261228100000): the text unchanged when it has the shape the server's CHECK asks for, a zone
     * this device doesn't know included; else null (iOS `ServerBounds.cancelBy`).
     */
    public fun cancelBy(value: String?): String? = value?.takeIf(CANCEL_BY::matches)

    /** Finite and within 0…100 000; a non-finite quantity becomes 1. */
    public fun quantity(value: Double): Double = if (value.isFinite()) value.coerceIn(0.0, 100_000.0) else 1.0

    /** Prices and budgets: finite and within 0…[MAX_AMOUNT]; non-finite becomes null. */
    public fun amount(value: Double?): Double? = value?.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_AMOUNT)

    /**
     * Whole seconds since 1970 for a stored time, or null when it isn't a real
     * instant. iOS dates are doubles that companions may hand over as NaN or
     * huge values, so this takes seconds as a Double: before 1970 becomes 0,
     * after year 9999 the last second.
     */
    public fun epochSeconds(secondsSince1970: Double): Long? {
        if (!secondsSince1970.isFinite()) return null
        return floor(secondsSince1970).coerceIn(0.0, LATEST_EPOCH_SECOND.toDouble()).toLong()
    }

    /** [epochSeconds] for an [Instant] (always finite). */
    public fun epochSeconds(instant: Instant): Long = instant.epochSecond.coerceIn(0L, LATEST_EPOCH_SECOND)

    /** The instant for stored whole seconds, brought into the same range. */
    public fun instant(epochSeconds: Long): Instant = Instant.ofEpochSecond(epochSeconds.coerceIn(0L, LATEST_EPOCH_SECOND))

    // Bills (20261107160000, M7 §1.7; personal bills too, so a bill behaves the same anywhere). iOS
    // ServicesSharedListItemMerge.swift:106-134.

    /** `bills.merchant`'s CHECK: 1-200 characters (iOS `billMerchantLength`). */
    public const val BILL_MERCHANT_LENGTH: Int = 200

    /** `bill_lines.name`: 1-200 characters (iOS `billLineNameLength`). */
    public const val BILL_LINE_NAME_LENGTH: Int = 200

    /** A guest's name (`bill_participants.name`) and a settlement's guest names: 1-60 characters (iOS `billGuestNameLength`). */
    public const val BILL_GUEST_NAME_LENGTH: Int = 60

    /** Each amount, and a bill's lines together: at most 1,000,000,000 minor units (iOS `billMaxMinor`, `BillMath.maxMinor`). */
    public const val BILL_MAX_MINOR: Long = 1_000_000_000L

    /** `bill_lines.quantity`: 1-999 (iOS `billMaxQuantity`, `BillMath.maxQuantity`). */
    public const val BILL_MAX_QUANTITY: Long = 999L

    /** The editor's limits, as `bill_lines_guard` and `bill_participants_guard` enforce them (iOS `billMaxLines`, `billMaxPeople`). */
    public const val BILL_MAX_LINES: Int = 300
    public const val BILL_MAX_PEOPLE: Int = 50

    /**
     * A bill's text (merchant, line name, guest name): trimmed, cut to [limit] scalars at a grapheme boundary ([text]) and
     * trimmed again; null when nothing is left (iOS `billText`, :104-108).
     */
    public fun billText(
        value: String?,
        limit: Int,
    ): String? {
        value ?: return null
        val cut = SwiftText.trimmed(text(SwiftText.trimmed(value), limit))
        return cut.ifEmpty { null }
    }

    /** An amount clamped to 0…[BILL_MAX_MINOR] (iOS `billAmount`, :111). */
    public fun billAmount(minor: Long): Long = minor.coerceIn(0L, BILL_MAX_MINOR)

    /** A quantity clamped to 1…[BILL_MAX_QUANTITY] (iOS `billQuantity`, :114). */
    public fun billQuantity(quantity: Long): Long = quantity.coerceIn(1L, BILL_MAX_QUANTITY)

    // Balances (20261107170000, M8 §9.1; iOS ServicesSharedListItemMerge.swift:136-147)

    /** `clearlist_profiles.pay_<provider>`: the longest handle any provider's CHECK accepts (Monzo's 40; iOS `paymentHandleLength`). */
    public const val PAYMENT_HANDLE_LENGTH: Int = 40

    /** A quick expense's shares per person (the editor's stepper; iOS `expenseMaxShares`). */
    public const val EXPENSE_MAX_SHARES: Long = 99

    /** A recurring template's weight per share (`bill_recurrences_guard`; iOS `recurrenceMaxWeight`). */
    public const val RECURRENCE_MAX_WEIGHT: Long = 1000

    /** Live templates per list's tree ("A list can have at most 20 recurring bills"; iOS `recurrenceMaxPerList`). */
    public const val RECURRENCE_MAX_PER_LIST: Int = 20

    /** Rows of one payment (a converted settle-up, or chunks of 10^9): `bill_settlements_guard`'s group limit (iOS `settlementMaxRows`). */
    public const val SETTLEMENT_MAX_ROWS: Int = 20

    // Places and date ranges (20261107140000, 20261107140100; iOS ServicesSharedListItemMerge.swift:86-184)

    /** `grocery_lists.place_address`'s CHECK: 1-500 characters (iOS `addressLength`). */
    public const val ADDRESS_LENGTH: Int = 500

    /** `place_maps_id`: 1-200 printable ASCII characters (iOS `mapsIDLength`). */
    public const val MAPS_ID_LENGTH: Int = 200

    /** `place_tz`: at most 64 characters (iOS `timeZoneIDLength`). */
    public const val TIME_ZONE_ID_LENGTH: Int = 64

    /**
     * The longest event (`grocery_lists_event_consistency`, 20261107140100): an end more than 366 days after the start
     * is dropped (iOS `maxEventSpanSeconds`, :97).
     */
    public const val MAX_EVENT_SPAN_SECONDS: Long = 366L * 86_400

    /**
     * A coordinate to 6 decimal places (about 11 cm), half away from zero, -0 becoming 0 (iOS `coordinate`, :99-104):
     * the same IEEE operations, so both platforms agree bit for bit.
     */
    public fun coordinate(v: Double): Double {
        val r = sign(v) * floor(abs(v) * 1_000_000.0 + 0.5) / 1_000_000.0
        return if (r == 0.0) 0.0 else r
    }

    /**
     * The place the server's CHECKs accept, field by field, or null (iOS `place`, :106-123; design §1.1):
     * - the name trimmed, cut to [DISPLAY_NAME_LENGTH] and trimmed again (so the rule is idempotent); empty means none;
     * - the address's lines (split at `\n`/`\r`) trimmed, empty ones dropped, joined with ", ", cut to [ADDRESS_LENGTH]
     *   and trimmed; empty means no address;
     * - each coordinate finite and in range (else no place), then [coordinate];
     * - the Maps ID and the zone kept only when valid: **dropped**, never cut.
     * `place(place(p)) == place(p)`.
     */
    public fun place(p: Place?): Place? {
        p ?: return null
        val name = SwiftText.trimmed(text(SwiftText.trimmed(p.name), DISPLAY_NAME_LENGTH))
        if (name.isEmpty() || !p.latitude.isFinite() || p.latitude !in -90.0..90.0) return null
        if (!p.longitude.isFinite() || p.longitude !in -180.0..180.0) return null
        return Place(
            name = name,
            address = address(p.address),
            latitude = coordinate(p.latitude),
            longitude = coordinate(p.longitude),
            appleMapsId = mapsId(p.appleMapsId),
            timeZoneId = timeZoneId(p.timeZoneId),
        )
    }

    /** The address on one line (see [place]), or null when nothing is left (iOS `address`, :125-131). */
    public fun address(value: String?): String? {
        value ?: return null
        val lines = value.split('\n', '\r').map(SwiftText::trimmed).filter { it.isNotEmpty() }
        return SwiftText.trimmed(text(lines.joinToString(", "), ADDRESS_LENGTH)).ifEmpty { null }
    }

    /** An Apple Maps place ID: 1-[MAPS_ID_LENGTH] scalars, each U+0021…U+007E; else null (iOS `mapsID`, :133-142). */
    public fun mapsId(value: String?): String? {
        if (value.isNullOrEmpty()) return null
        // Printable ASCII is one UTF-16 unit per scalar, so units count scalars here.
        if (value.length > MAPS_ID_LENGTH || value.any { it.code !in 0x21..0x7E }) return null
        return value
    }

    /**
     * An IANA zone name the server's pattern accepts (`^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$`, at most
     * [TIME_ZONE_ID_LENGTH]), checked by character with no regex; else null (iOS `timeZoneID`, :144-159).
     */
    public fun timeZoneId(value: String?): String? {
        if (value.isNullOrEmpty() || value.codePointCount(0, value.length) > TIME_ZONE_ID_LENGTH) return null
        val parts = value.split('/')
        if (parts.size !in 1..3) return null
        for ((index, part) in parts.withIndex()) {
            val first = part.firstOrNull() ?: return null
            if (index == 0 && !isAsciiLetter(first)) return null
            if (!part.all { isAsciiLetter(it) || it in '0'..'9' || it == '_' || it == '+' || it == '-' }) return null
        }
        return value
    }

    /**
     * The end when it counts: both set, the end not before the start and at most 366 days after it, compared in whole
     * seconds as they're stored. Otherwise null; a kept end is returned unchanged (iOS `eventEnd`, :161-168).
     */
    public fun eventEnd(
        end: Instant?,
        start: Instant?,
    ): Instant? {
        if (end == null || start == null) return null
        return end.takeIf { eventEndSeconds(epochSeconds(end), epochSeconds(start)) != null }
    }

    /** [eventEnd] in stored whole seconds (iOS `eventEndSeconds`, :170-174). */
    public fun eventEndSeconds(
        end: Long?,
        start: Long?,
    ): Long? {
        if (end == null || start == null || end < start || end - start > MAX_EVENT_SPAN_SECONDS) return null
        return end
    }

    // Trips and plans (20261107150000; iOS ServicesSharedListItemMerge.swift:239-337; M5 design §1.6). Checked code point by
    // code point, with no regex, so the JDK and ART agree.

    /** `list_items.booking_ref`'s CHECK: 1-200 characters, no C0/C1 control (iOS `bookingRefLength`, :179). */
    public const val BOOKING_REF_LENGTH: Int = 200

    /** `list_items.cost_minor`'s CHECK: 0…1 000 000 000 minor units (iOS `maxMinor`; M7 shares it). */
    public const val MAX_MINOR: Long = 1_000_000_000L

    /** `list_items.duration_minutes`'s CHECK: 1…10 080 (a week; iOS `maxDurationMinutes`). */
    public const val MAX_DURATION_MINUTES: Int = 10_080

    /** The longest plan (`list_items_plan_times`): an end more than 7 days after the start is dropped (iOS `maxPlanSpanSeconds`). */
    public const val MAX_PLAN_SPAN_SECONDS: Long = 7L * 86_400

    /** `grocery_lists.sort_order_in_parent`'s CHECK: −1 000 000…1 000 000 (iOS `maxSortOrderInParent`). */
    public const val MAX_SORT_ORDER_IN_PARENT: Int = 1_000_000

    /**
     * A booking reference on one line (iOS `bookingRef`, :189-210): Unicode White_Space (line breaks included) collapses to
     * single U+0020s, other C0 (U+0000-U+001F) and C1 (U+007F-U+009F) controls are removed (they don't break a run of
     * spaces), leading and trailing spaces go, then [text] with [BOOKING_REF_LENGTH] and a trailing space left by the cut
     * goes too. Empty means null. Idempotent: `bookingRef(bookingRef(x)) == bookingRef(x)`.
     */
    public fun bookingRef(value: String?): String? {
        value ?: return null
        val line = StringBuilder()
        var space = false
        var index = 0
        while (index < value.length) {
            val scalar = value.codePointAt(index)
            index += Character.charCount(scalar)
            when {
                isWhiteSpaceProperty(scalar) -> space = true
                scalar <= 0x1F || scalar in 0x7F..0x9F -> continue
                else -> {
                    if (space && line.isNotEmpty()) line.append(' ')
                    space = false
                    line.appendCodePoint(scalar)
                }
            }
        }
        val cut = text(line.toString(), BOOKING_REF_LENGTH).trimEnd(' ')
        return cut.ifEmpty { null }
    }

    /**
     * Unicode's White_Space property (Swift's `Unicode.Scalar.Properties.isWhitespace`), which Java's `isWhitespace` doesn't
     * match: it counts the no-break spaces and NEL, and not U+001C…U+001F.
     */
    private fun isWhiteSpaceProperty(scalar: Int): Boolean =
        scalar in 0x09..0x0D ||
            scalar == 0x20 ||
            scalar == 0x85 ||
            scalar == 0xA0 ||
            scalar == 0x1680 ||
            scalar in 0x2000..0x200A ||
            scalar == 0x2028 ||
            scalar == 0x2029 ||
            scalar == 0x202F ||
            scalar == 0x205F ||
            scalar == 0x3000

    /**
     * A cost the server's CHECKs accept, or null (iOS `cost`, :213-224): both parts set, `0 ≤ minor ≤ MAX_MINOR`, and
     * [currency] exactly 3 ASCII letters (uppercased). Never cut.
     */
    public fun cost(
        minor: Long?,
        currency: String?,
    ): Pair<Long, String>? {
        if (minor == null || currency == null || minor !in 0..MAX_MINOR) return null
        // Three ASCII letters are three UTF-16 units; anything else (a surrogate pair, a non-ASCII letter) fails here.
        if (currency.length != 3 || !currency.all(::isAsciiLetter)) return null
        return minor to String(CharArray(3) { if (currency[it] in 'a'..'z') currency[it] - 32 else currency[it] })
    }

    // The link price (20261107200100, M9e §2.2; iOS ServicesSharedListItemMerge.swift `linkPriceKeyLength`, `linkPrice`).

    /** `list_items.link_price_key`'s CHECK: exactly 16 lowercase hex digits (iOS `linkPriceKeyLength`). */
    public const val LINK_PRICE_KEY_LENGTH: Int = LinkPriceBaseline.KEY_LENGTH

    /**
     * The link price the server's CHECKs accept, all four or null (iOS `linkPrice(minor:currency:at:key:)`): the amount in
     * 1…9 999 999 999 minor units, the code three ASCII capitals (not uppercased), the time in whole seconds within
     * [epochSeconds]' range (else null), the key 16 of `0-9a-f`. The rule lives in [LinkPriceBaseline.bounded], since
     * `core/model` can't see this module and its `from` needs it.
     */
    public fun linkPrice(
        minor: Long?,
        currency: String?,
        at: Instant?,
        key: String?,
    ): LinkPriceBaseline? = LinkPriceBaseline.bounded(minor, currency, at, key)

    /** A duration in minutes within 1…[MAX_DURATION_MINUTES], else null (iOS `duration`, :226-230). */
    public fun duration(minutes: Int?): Int? = minutes?.takeIf { it in 1..MAX_DURATION_MINUTES }

    /** A real Gregorian date "yyyy-MM-dd" in ASCII digits, years 1970…9999, unchanged; else null (iOS `dayDate`, :232-250). */
    public fun dayDate(value: String?): String? {
        if (value == null || value.length != 10 || value[4] != '-' || value[7] != '-') return null

        fun number(range: IntRange): Int? {
            var result = 0
            for (index in range) {
                val char = value[index]
                if (char !in '0'..'9') return null
                result = result * 10 + (char - '0')
            }
            return result
        }
        val year = number(0..3) ?: return null
        val month = number(5..6) ?: return null
        val day = number(8..9) ?: return null
        if (year !in 1970..9999 || month !in 1..12) return null
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val days = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[month - 1]
        return value.takeIf { day in 1..days }
    }

    /**
     * The times triple as the server stores it (`list_items_plan_times`; iOS `planTimes`, :252-259), in whole seconds: the
     * end is null unless the start is set and `start ≤ end ≤ start + MAX_PLAN_SPAN_SECONDS`; the duration goes through
     * [duration], then is null whenever the end is kept.
     */
    public fun planTimes(
        start: Long?,
        end: Long?,
        duration: Int?,
    ): Triple<Long?, Long?, Int?> {
        val kept = if (start != null && end != null && end >= start && end - start <= MAX_PLAN_SPAN_SECONDS) end else null
        return Triple(start, kept, if (kept == null) duration(duration) else null)
    }

    /** `grocery_lists.layout`: 1-32 ASCII lowercase letters, else null (iOS `layout`, :261-262). */
    public fun layout(value: String?): String? = lowercaseWord(value, 32)

    /** `list_items.travel_mode_to_next`: 1-16 ASCII lowercase letters, else null (iOS `travelMode`, :264-265). */
    public fun travelMode(value: String?): String? = lowercaseWord(value, 16)

    /** `sort_order_in_parent` clamped into its CHECK's range (iOS `sortOrderInParent`, :267-270). */
    public fun sortOrderInParent(value: Int?): Int? = value?.coerceIn(-MAX_SORT_ORDER_IN_PARENT, MAX_SORT_ORDER_IN_PARENT)

    /** ASCII lowercase letters are one UTF-16 unit each, so units count scalars here (iOS `lowercaseWord`, :272-276). */
    private fun lowercaseWord(
        value: String?,
        limit: Int,
    ): String? = value?.takeIf { it.isNotEmpty() && it.length <= limit && it.all { char -> char in 'a'..'z' } }

    private fun isAsciiLetter(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z'

    /**
     * Postgres `char_length` counts Unicode scalars (code points); cut at a
     * grapheme-cluster boundary so an emoji or accented letter is never split.
     */
    public fun text(
        value: String,
        limit: Int,
    ): String {
        if (value.codePointCount(0, value.length) <= limit) return value
        val clusters = BreakIterator.getCharacterInstance().apply { setText(value) }
        var scalars = 0
        var end = 0
        var start = clusters.first()
        var next = clusters.next()
        while (next != BreakIterator.DONE) {
            scalars += value.codePointCount(start, next)
            if (scalars > limit) break
            end = next
            start = next
            next = clusters.next()
        }
        return value.substring(0, end)
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import com.mwbm.clearlist.core.featureslogic.ShiftLaterPlans
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.V2Flags
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import kotlinx.coroutines.flow.Flow

/**
 * The app's settings and remembered choices (iOS `@AppStorage` / `UserDefaults`
 * under the same `clearlist.*` keys; inventory §5.23). Reads never wait: the
 * app's store is loaded at launch. [flow] emits the current value at once and
 * then every change; [set] returns once the value is saved.
 */
public interface AppSettings {
    /** The value now: [AppSetting.default] when unset or unreadable. */
    public operator fun <T> get(setting: AppSetting<T>): T

    /** The value now, then each change (equal values are not repeated). */
    public fun <T> flow(setting: AppSetting<T>): Flow<T>

    /** Saves [value]; throws `IOException` when it can't be written, and the setting keeps its old value. */
    public suspend fun <T> set(
        setting: AppSetting<T>,
        value: T,
    )

    /** Forgets the stored value, so the setting reads as its default again (iOS `removeObject(forKey:)`). */
    public suspend fun remove(setting: AppSetting<*>)
}

/** What a setting is stored as: the kinds of value a preferences file holds. */
public sealed interface StoredValue {
    public val value: Any

    public data class Bool(
        override val value: Boolean,
    ) : StoredValue

    public data class Whole(
        override val value: Int,
    ) : StoredValue

    /** A whole number that does not fit in an [Int], such as seconds since 1970. An older file may still hold an [Int]. */
    public data class Wide(
        override val value: Long,
    ) : StoredValue

    public data class Decimal(
        override val value: Double,
    ) : StoredValue

    public data class Text(
        override val value: String,
    ) : StoredValue
}

/**
 * One setting: its iOS key, its iOS default, and how its value is stored. A
 * stored value that is missing, of another type, or not a value the setting
 * can hold (an unknown style, a damaged date) reads as [default], as iOS falls
 * back for each of them.
 *
 * [backedUp] settings go into backups and move to a new phone with the app's
 * data, as iOS restores UserDefaults with the device; the rest name something
 * that only means anything on this device (a photo-library id, an invite
 * waiting for sign-in) and never leave it.
 */
public class AppSetting<T> private constructor(
    public val key: String,
    public val default: T,
    public val backedUp: Boolean,
    private val read: (Any) -> T?,
    private val write: (T) -> StoredValue?,
) {
    /** The value [stored] holds (a Boolean, Int, Double or String, as [encode] makes them), else [default]. */
    public fun decode(stored: Any?): T = stored?.let(read) ?: default

    /** How [value] is stored, or null when there is nothing to store (a cleared date), so the key is removed. */
    public fun encode(value: T): StoredValue? = write(value)

    override fun toString(): String = key

    public companion object {
        // Settings screen (ViewsSettingsView.swift), in its order.

        /** Appearance ▸ Style. Unknown → Native (UtilitiesStyle.swift:58, :95). */
        public val APP_STYLE: AppSetting<AppStyle> =
            choice("clearlist.appStyle", AppStyle.NATIVE, AppStyle::fromRaw) { it.raw }

        /** Appearance ▸ Light & Dark. Unknown → System (ClearlistApp.swift:110, :126-135; ViewsSettingsView.swift:20). */
        public val COLOR_SCHEME: AppSetting<AppColorScheme> =
            choice("clearlist.colorScheme", AppColorScheme.SYSTEM, AppColorScheme::fromRaw) { it.raw }

        /** Appearance ▸ Pictures Next to Items. Off, no item shows a picture or an emoji (iOS `ItemPictureSetting`). */
        public val ITEM_PICTURES: AppSetting<Boolean> = bool("clearlist.itemPictures", true)

        /**
         * Appearance ▸ Default Accent Color: a colour hex, or "" for Auto (the list
         * kind's own colour; ViewsSettingsView.swift:21, ViewsNewListSheet.swift:46-48).
         * Text iOS's `Color(hex:)` can't read as a colour reads as Auto.
         */
        public val DEFAULT_ACCENT_HEX: AppSetting<String> =
            text("clearlist.defaultAccentHex", "", accept = { it.isEmpty() || isColorHex(it) })

        /**
         * Appearance ▸ Currency, an ISO 4217 code. Empty → GBP (UtilitiesCurrency.swift:45, :52-59; iOS keeps
         * it in the App Group for widgets and intents). Text that isn't a code reads as GBP too.
         */
        public val CURRENCY_CODE: AppSetting<String> =
            text(CurrencyFormat.SETTINGS_KEY, CurrencyFormat.DEFAULT_CODE, accept = { it.matches(CURRENCY_CODE_SHAPE) })

        /** Shopping ▸ Shake to Suggest (ViewsSettingsView.swift:26, ViewsListDetailView.swift:166). */
        public val SHAKE_ENABLED: AppSetting<Boolean> = bool("clearlist.shakeEnabled", true)

        /** Shopping ▸ Keep Screen On, while shopping (ViewsSettingsView.swift:27, ViewsShoppingModeView.swift:123). */
        public val KEEP_SCREEN_ON: AppSetting<Boolean> = bool("clearlist.keepScreenOn", true)

        /** AI & Automation master switch: off until turned on (UtilitiesAISettings.swift:20, :36; ViewsSettingsView.swift:70-71). */
        public val AI_ENABLED: AppSetting<Boolean> = bool("clearlist.ai.enabled", false)

        /** "Add Items via Siri & Shortcuts". Sub-permissions are on until turned off (UtilitiesAISettings.swift:21, :53). */
        public val AI_ADDING_ITEMS: AppSetting<Boolean> = bool("clearlist.ai.addingItems", true)

        /** "Read Lists" (UtilitiesAISettings.swift:22). */
        public val AI_READING_LISTS: AppSetting<Boolean> = bool("clearlist.ai.readingLists", true)

        /** "Read Spending & Analytics" (UtilitiesAISettings.swift:23). */
        public val AI_READING_SPENDING: AppSetting<Boolean> = bool("clearlist.ai.readingSpending", true)

        /** "Create New Lists" (UtilitiesAISettings.swift:24). */
        public val AI_CREATING_LISTS: AppSetting<Boolean> = bool("clearlist.ai.creatingLists", true)

        /** "Check Off Items" (UtilitiesAISettings.swift:25). */
        public val AI_CHECKING_OFF: AppSetting<Boolean> = bool("clearlist.ai.checkingOff", true)

        /** Travel ▸ Calendar Scanning (ViewsSettingsView.swift:89, ViewsHomeView.swift:148). */
        public val TRAVEL_DETECTION_ENABLED: AppSetting<Boolean> = bool("clearlist.travelDetectionEnabled", true)

        /**
         * Travel ▸ Temperature: Automatic (the locale's weather unit), Celsius or Fahrenheit. Unknown → Automatic
         * (UtilitiesWeather.swift:76-96; docs/plans/designs/M4-places-weather.md §4.5). Stored like every setting: local,
         * and restored with the device.
         */
        public val TEMPERATURE_UNIT: AppSetting<TemperatureUnit> =
            choice("clearlist.temperatureUnit", TemperatureUnit.AUTO, TemperatureUnit::fromRaw) { it.raw }

        /** Lists ▸ Default List Type. Unknown → Grocery (ViewsSettingsView.swift:30, ViewsNewListSheet.swift:44-45). */
        public val DEFAULT_LIST_TYPE: AppSetting<ListType> =
            choice("clearlist.defaultListType", ListType.GROCERY, { raw -> ListType.entries.firstOrNull { it.raw == raw } }) { it.raw }

        /** Lists ▸ Smart Quantity Suggestions (ViewsSettingsView.swift:31, ViewsListDetailView.swift:207). */
        public val SMART_SUGGESTIONS: AppSetting<Boolean> = bool("clearlist.smartSuggestions", true)

        /**
         * Lists ▸ Cross Out With: a double tap (the default) or the long-press menu. Unknown → Double Tap
         * (UtilitiesCrossOut.swift:18-27; the list screen reads it, docs/plans/designs/M2-cross-out.md §4).
         */
        public val CROSS_OUT_GESTURE: AppSetting<CrossOutGesture> =
            choice("clearlist.crossOutGesture", CrossOutGesture.DOUBLE_TAP, CrossOutGesture::fromRaw) { it.raw }

        // Remembered by screens and services.

        /** "Continue without an account" was chosen, so the app opens without signing in (ClearlistApp.swift:114, ViewsAuthView.swift:154). */
        public val SKIPPED_AUTH: AppSetting<Boolean> = bool("clearlist.skippedAuth", false)

        /**
         * An invite link opened while signed out, redeemed after sign-in (ClearlistApp.swift:118, ContentView.swift:24).
         * It is a bearer token, so it stays on this device.
         */
        public val PENDING_INVITE_TOKEN: AppSetting<String> = text("clearlist.pendingInviteToken", "", backedUp = false)

        /**
         * When [PENDING_INVITE_TOKEN] was stored, in seconds since 1970. The token is dropped after 24 hours
         * (PendingInviteStore.swift). This device only, and never logged.
         */
        public val PENDING_INVITE_SAVED_AT: AppSetting<Long> = wide("clearlist.pendingInviteSavedAt", 0L, backedUp = false)

        /** A list Home should open (widgets, intents, a template; ContentView.swift:33, ViewsHomeView.swift:156). One-shot, this device only. */
        public val OPEN_LIST_ID: AppSetting<String> = text("clearlist.openListID", "", backedUp = false)

        /** "Show today" asked for V2's Home (iOS `ShowTodayIntent.openKey`): the shell shows it, once. This device only. */
        public val OPEN_TODAY: AppSetting<Boolean> = bool("clearlist.openToday", false, backedUp = false)

        /**
         * What a widget link asks of the list it opens (docs/widgets/DESIGN.md W21; iOS `clearlist.openListAction`):
         * `<list id lowercase>|<add, shop or review>` ([ListOpenAction.stored]), written before [OPEN_LIST_ID], consumed once by
         * that list's screen and dropped after 30 s if the list never opens. One-shot, this device only.
         */
        public val OPEN_LIST_ACTION: AppSetting<String> = text("clearlist.openListAction", "", backedUp = false)

        /** A widget link or Quick Settings tile asked for the receipt scanner (iOS `clearlist.openReceiptScanner`); the shell opens it once. */
        public val OPEN_RECEIPT_SCANNER: AppSetting<Boolean> = bool("clearlist.openReceiptScanner", false, backedUp = false)

        /** `clearlist://inbox` asked for the Smart Inbox sheet; the shell opens it once, when the inbox is on. */
        public val OPEN_INBOX: AppSetting<Boolean> = bool("clearlist.openInboxLink", false, backedUp = false)

        /** `clearlist://group` asked for this group's page (its lowercase id); the shell opens it once. */
        public val OPEN_GROUP_ID: AppSetting<String> = text("clearlist.openGroupID", "", backedUp = false)

        /**
         * The bill a bill alert's tap opens (holiday plan M7 §4.3; ClearlistApp.swift:45-53): its lowercase id, written before
         * [OPEN_LIST_ID]; the list's screen opens it once that list's bills are loaded, then clears it. One-shot, this device only.
         */
        public val OPEN_BILL_ID: AppSetting<String> = text("clearlist.openBillID", "", backedUp = false)

        /**
         * The payment a settlement alert's tap opens (holiday plan M8 §9.10; iOS `AlertRoute.openSettlementKey`,
         * ClearlistApp.swift): its lowercase id, written before [OPEN_LIST_ID]; the list's Balances screen opens its prompt when
         * the user is to answer it, then clears it. Cleared with the other open requests on an account change. One-shot, this
         * device only.
         */
        public val OPEN_SETTLEMENT_ID: AppSetting<String> = text("clearlist.openSettlementID", "", backedUp = false)

        /**
         * The invite links dismissed from the Groups tab's Invitations, comma-separated (iOS `DismissedInvites`). Forgotten
         * with the account.
         */
        public val INVITES_DISMISSED: AppSetting<String> = text("clearlist.v2.dismissedInvites", "", backedUp = false)

        /**
         * The bill pick banners dismissed on this device (holiday plan M7 §5.2; iOS `BillBannerStore`,
         * ViewsBillsListView.swift:218-230): read and written through [BillBannerStore]. iOS keeps a string array in
         * `UserDefaults` (restored with the device); here one text of comma-separated lowercase ids, backed up likewise.
         */
        public val DISMISSED_BILL_BANNERS: AppSetting<String> = text(BillBannerStore.KEY, "")

        /**
         * The starter Groceries list, seeded once per install: its id, or "none" when the store wasn't empty
         * (ContentView.swift:19, :275-276; ModelsList.swift:523). Restored with the lists, so a restore never seeds a second one.
         */
        public val NATIVE_GROCERY_LIST_ID: AppSetting<String> = text("clearlist.nativeGroceryListID", "")

        /** The receipt whose Buy Again card was closed (ViewsHomeView.swift:121, :285, :676). */
        public val BUY_AGAIN_DISMISSED_RECEIPT_ID: AppSetting<String> = text("clearlist.buyAgainDismissedReceiptID", "")

        /** How often the add-bar tip has shown; it stops after 5 (ViewsListDetailView.swift:205, :568). */
        public val TIP_SHOWN_COUNT: AppSetting<Int> = whole("clearlist.tipShownCount", 0)

        /** When shake-to-suggest last fired, in seconds since 1970 (ViewsListDetailView.swift:164, :2124-2125). */
        public val SHAKE_LAST_TRIGGER: AppSetting<Double> = decimal("clearlist.shakeLastTrigger", 0.0)

        /** Shake suggestions closed in a row without adding one; 3 or more lengthens the cooldown (ViewsListDetailView.swift:165, :2123). */
        public val SHAKE_DISMISS_NO_ADD: AppSetting<Int> = whole("clearlist.shakeDismissNoAdd", 0)

        /** The list screen's AI tip was closed (ViewsListDetailView.swift:435, ViewsComponentsAIHintBanner.swift:22). */
        public val AI_HINT_LIST_DETAIL_DISMISSED: AppSetting<Boolean> = bool("clearlist.ai.hint.listdetail.dismissed", false)

        /** Analytics' AI tip was closed (ViewsAnalyticsView.swift:72, ViewsComponentsAIHintBanner.swift:22). */
        public val AI_HINT_ANALYTICS_DISMISSED: AppSetting<Boolean> = bool("clearlist.ai.hint.analytics.dismissed", false)

        /**
         * Settings ▸ Trips ▸ Shift Later Plans: a time change moves later plans of the day that would overlap (holiday plan
         * M5, design §7; iOS `TripPlanEdits.key`, ServicesTripPlanEdits.swift:16; ViewsSettingsView.swift:33).
         */
        public val SHIFT_LATER_PLANS: AppSetting<Boolean> = bool(ShiftLaterPlans.KEY, true)

        /**
         * Settings ▸ Lists ▸ Default Travel Mode: Walk, Drive or Transit, for a gap whose earlier plan sets none (holiday plan M6;
         * iOS `TravelDefaults.key`, ViewsTravelGap.swift `TravelGapSlot`; ViewsSettingsView.swift:34, :776-779). The M5 schema has no trip-level
         * default, so this is a setting on this device. Anything else reads as Walk.
         */
        public val DEFAULT_TRAVEL_MODE: AppSetting<TravelMode> =
            choice("clearlist.trip.defaultTravelMode", TravelMode.WALK, TravelMode::fromRaw) { it.raw }

        /**
         * Settings ▸ Lists ▸ Leave Reminders: "Leave in 10 min for Tower of London" before a trip's next plan (holiday plan M9a §2.6;
         * iOS `LeaveReminders.key`, ServicesNowNext.swift:25, ViewsSettingsView.swift:35, :782). On unless turned off.
         */
        public val LEAVE_REMINDERS: AppSetting<Boolean> = bool("clearlist.trip.leaveReminders", true)

        /**
         * "Not Now" on the Day screen's "Know when to leave" card (iOS `LeaveReminders.dismissedKey`, ServicesNowNext.swift:26;
         * ViewsLeavePromptCard.swift:20). This device only.
         */
        public val LEAVE_PROMPT_DISMISSED: AppSetting<Boolean> = bool("clearlist.trip.leavePromptDismissed", false, backedUp = false)

        /**
         * The trip day a link or a "Leave in 10 min" tap opens, `<stop lowercase>|<yyyy-MM-dd>` ([com.mwbm.clearlist.core.featureslogic
         * .TripDayLink.stored]); written before [OPEN_LIST_ID], read once by that trip's screen (iOS `LeaveReminders.openTripDayKey`,
         * ServicesNowNext.swift:28). One-shot, this device only.
         */
        public val OPEN_TRIP_DAY: AppSetting<String> = text("clearlist.openTripDay", "", backedUp = false)

        /** Background location was asked for, so a refusal shows "Arrival Alerts Off" (ServicesLocationService.swift:48, :76, :103). This device only. */
        public val LOCATION_REQUESTED_ALWAYS: AppSetting<Boolean> = bool("clearlist.location.requestedAlways", false, backedUp = false)

        /**
         * F8 §3: how often a suggestion was kept as offered, read and written through [SuggestionTallyStore] only (iOS
         * `SuggestionTally.defaultsKey`, UtilitiesSuggestionTally.swift, a dictionary in `UserDefaults`, restored with the device). Not
         * a setting, so not in [ALL]: counts on this device, never synced or sent; Send Feedback shows them in the email.
         */
        internal val SUGGESTION_TALLY: AppSetting<String> = text(SuggestionTally.KEY, "")

        /**
         * Smart Inbox: file what is shared and captured automatically, off until turned on, read and written through
         * [com.mwbm.clearlist.core.data.inbox.InboxSmartFiling] only (iOS `InboxSmartFiling.defaultsKey`, ServicesInboxUploader.swift).
         * Not backed up and cleared whenever an account leaves (P1-M2): it is the signed-in account's opt-in, so a restore or the next
         * account on the phone never inherits it. Its settings row is Settings ▸ Smart Inbox (A-04), which reads the server's.
         */
        internal val INBOX_SMART_FILING: AppSetting<Boolean> = bool("clearlist.inbox.smartFiling", false, backedUp = false)

        /** The server reads any kind of capture for this account; through [com.mwbm.clearlist.core.data.inbox.InboxReadsBlocks] only. */
        internal val INBOX_UNIVERSAL: AppSetting<Boolean> = bool("clearlist.inbox.universal", false, backedUp = false)

        /** ClearList V2's tabs (iOS `V2Flags.shellKey`, UtilitiesShellTab.swift): off by default; read through [V2Switch]. */
        public val V2_SHELL: AppSetting<Boolean> = bool(V2Flags.SHELL_KEY, false)

        /** The screen V2 opens on (iOS `StartScreen.key`, UtilitiesShellTab.swift). Unknown → Lists. */
        public val V2_START_SCREEN: AppSetting<StartScreen> =
            choice(StartScreen.KEY, StartScreen.LISTS, StartScreen::fromRaw) { it.raw }

        /**
         * What the person hid, dismissed or put off on V2's Home, and which lists they open, read and written through
         * [HomeFeedStore] only (iOS `HomeFeedPrefs.key`, UtilitiesHomeFeed.swift). The account's ids and names: cleared whenever
         * an account leaves.
         */
        internal val HOME_FEED: AppSetting<String> = text(HomeFeedPrefs.KEY, "")

        /** The projects whose suggested tasks were hidden, their ids each followed by a space (iOS `ProjectPage.hiddenSuggestions`). */
        public val V2_PROJECT_SUGGESTIONS_HIDDEN: AppSetting<String> = text("clearlist.v2.projectSuggestionsHidden", "")

        /** The lists whose "Make It a Project Again" was put off, likewise (iOS `ProjectRestoreBanner.dismissed`). */
        public val V2_PROJECT_RESTORE_DISMISSED: AppSetting<String> = text("clearlist.v2.projectRestoreDismissed", "")

        /** Every setting, in the order above. */
        public val ALL: List<AppSetting<*>> =
            listOf(
                APP_STYLE,
                COLOR_SCHEME,
                ITEM_PICTURES,
                DEFAULT_ACCENT_HEX,
                CURRENCY_CODE,
                SHAKE_ENABLED,
                KEEP_SCREEN_ON,
                AI_ENABLED,
                AI_ADDING_ITEMS,
                AI_READING_LISTS,
                AI_READING_SPENDING,
                AI_CREATING_LISTS,
                AI_CHECKING_OFF,
                TRAVEL_DETECTION_ENABLED,
                TEMPERATURE_UNIT,
                DEFAULT_LIST_TYPE,
                SMART_SUGGESTIONS,
                CROSS_OUT_GESTURE,
                SHIFT_LATER_PLANS,
                DEFAULT_TRAVEL_MODE,
                LEAVE_REMINDERS,
                SKIPPED_AUTH,
                PENDING_INVITE_TOKEN,
                PENDING_INVITE_SAVED_AT,
                INVITES_DISMISSED,
                OPEN_TODAY,
                OPEN_LIST_ID,
                OPEN_LIST_ACTION,
                OPEN_RECEIPT_SCANNER,
                OPEN_INBOX,
                OPEN_GROUP_ID,
                OPEN_BILL_ID,
                OPEN_TRIP_DAY,
                OPEN_SETTLEMENT_ID,
                DISMISSED_BILL_BANNERS,
                NATIVE_GROCERY_LIST_ID,
                BUY_AGAIN_DISMISSED_RECEIPT_ID,
                TIP_SHOWN_COUNT,
                SHAKE_LAST_TRIGGER,
                SHAKE_DISMISS_NO_ADD,
                AI_HINT_LIST_DETAIL_DISMISSED,
                AI_HINT_ANALYTICS_DISMISSED,
                LEAVE_PROMPT_DISMISSED,
                LOCATION_REQUESTED_ALWAYS,
                V2_SHELL,
                V2_START_SCREEN,
                HOME_FEED,
                V2_PROJECT_SUGGESTIONS_HIDDEN,
                V2_PROJECT_RESTORE_DISMISSED,
            )

        private val byKey: Map<String, AppSetting<*>> by lazy { ALL.associateBy { it.key } }

        public fun forKey(key: String): AppSetting<*>? = byKey[key]

        private val CURRENCY_CODE_SHAPE = Regex("[A-Z]{3}")

        /** Whether iOS `Color(hex:)` reads [text] as a colour: 3, 6 or 8 hex digits once anything but letters and digits is dropped. */
        internal fun isColorHex(text: String): Boolean {
            val digits = text.filter { it.isLetterOrDigit() }
            return digits.length in setOf(3, 6, 8) && digits.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
        }

        private fun bool(
            key: String,
            default: Boolean,
            backedUp: Boolean = true,
        ) = AppSetting(key, default, backedUp, { it as? Boolean }, StoredValue::Bool)

        private fun whole(
            key: String,
            default: Int,
            backedUp: Boolean = true,
        ) = AppSetting(key, default, backedUp, { it as? Int }, StoredValue::Whole)

        /** [Int] still reads: a build that stored seconds in an int leaves that value behind. */
        private fun wide(
            key: String,
            default: Long,
            backedUp: Boolean = true,
        ) = AppSetting(
            key,
            default,
            backedUp,
            { raw ->
                when (raw) {
                    is Long -> raw
                    is Int -> raw.toLong()
                    else -> null
                }
            },
            StoredValue::Wide,
        )

        private fun decimal(
            key: String,
            default: Double,
        ) = AppSetting(key, default, true, { (it as? Double)?.takeIf(Double::isFinite) }, StoredValue::Decimal)

        private fun text(
            key: String,
            default: String,
            backedUp: Boolean = true,
            accept: (String) -> Boolean = { true },
        ) = AppSetting(key, default, backedUp, { (it as? String)?.takeIf(accept) }, StoredValue::Text)

        private fun <E : Any> choice(
            key: String,
            default: E,
            fromRaw: (String) -> E?,
            raw: (E) -> String,
        ) = AppSetting(key, default, true, { (it as? String)?.let(fromRaw) }, { StoredValue.Text(raw(it)) })
    }
}

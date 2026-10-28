package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeParseException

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

/** What a setting is stored as: the four kinds of value a preferences file holds. */
public sealed interface StoredValue {
    public val value: Any

    public data class Bool(
        override val value: Boolean,
    ) : StoredValue

    public data class Whole(
        override val value: Int,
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

        /** Appearance ▸ Style. Unknown → Native (UtilitiesStyle.swift:51, :67). */
        public val APP_STYLE: AppSetting<AppStyle> =
            choice("clearlist.appStyle", AppStyle.NATIVE, AppStyle::fromRaw) { it.raw }

        /** Appearance ▸ Light & Dark. Unknown → System (ClearlistApp.swift:69, :85-91; ViewsSettingsView.swift:20). */
        public val COLOR_SCHEME: AppSetting<AppColorScheme> =
            choice("clearlist.colorScheme", AppColorScheme.SYSTEM, AppColorScheme::fromRaw) { it.raw }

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

        /** Shopping ▸ Shake to Suggest (ViewsSettingsView.swift:26, ViewsListDetailView.swift:154). */
        public val SHAKE_ENABLED: AppSetting<Boolean> = bool("clearlist.shakeEnabled", true)

        /** Shopping ▸ Keep Screen On, while shopping (ViewsSettingsView.swift:27, ViewsShoppingModeView.swift:101). */
        public val KEEP_SCREEN_ON: AppSetting<Boolean> = bool("clearlist.keepScreenOn", true)

        /** Features ▸ Find Receipts in Photos (ViewsSettingsView.swift:34; ServicesReceiptPhotoDetector.swift:50 reads unset as off). */
        public val AUTO_DETECT_RECEIPTS: AppSetting<Boolean> = bool("clearlist.autoDetectReceipts", false)

        /** AI & Automation master switch: off until turned on (UtilitiesAISettings.swift:20, :36; ViewsSettingsView.swift:64-65). */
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

        /** Travel ▸ Calendar Scanning (ViewsSettingsView.swift:83, ViewsHomeView.swift:122). */
        public val TRAVEL_DETECTION_ENABLED: AppSetting<Boolean> = bool("clearlist.travelDetectionEnabled", true)

        /** Lists ▸ Default List Type. Unknown → Grocery (ViewsSettingsView.swift:30, ViewsNewListSheet.swift:44-45). */
        public val DEFAULT_LIST_TYPE: AppSetting<ListType> =
            choice("clearlist.defaultListType", ListType.GROCERY, { raw -> ListType.entries.firstOrNull { it.raw == raw } }) { it.raw }

        /** Lists ▸ Smart Quantity Suggestions (ViewsSettingsView.swift:31, ViewsListDetailView.swift:175). */
        public val SMART_SUGGESTIONS: AppSetting<Boolean> = bool("clearlist.smartSuggestions", true)

        // Remembered by screens and services.

        /** "Continue without an account" was chosen, so the app opens without signing in (ClearlistApp.swift:73, ViewsAuthView.swift:154). */
        public val SKIPPED_AUTH: AppSetting<Boolean> = bool("clearlist.skippedAuth", false)

        /**
         * An invite link opened while signed out, redeemed after sign-in (ClearlistApp.swift:77, ContentView.swift:24).
         * It is a bearer token, so it stays on this device.
         */
        public val PENDING_INVITE_TOKEN: AppSetting<String> = text("clearlist.pendingInviteToken", "", backedUp = false)

        /** A list Home should open (widgets, intents, a template; ContentView.swift:33, ViewsHomeView.swift:130). One-shot, this device only. */
        public val OPEN_LIST_ID: AppSetting<String> = text("clearlist.openListID", "", backedUp = false)

        /**
         * The starter Groceries list, seeded once per install: its id, or "none" when the store wasn't empty
         * (ContentView.swift:19, :233-234; ModelsList.swift:474). Restored with the lists, so a restore never seeds a second one.
         */
        public val NATIVE_GROCERY_LIST_ID: AppSetting<String> = text("clearlist.nativeGroceryListID", "")

        /** The receipt whose Buy Again card was closed (ViewsHomeView.swift:95, :160, :542). */
        public val BUY_AGAIN_DISMISSED_RECEIPT_ID: AppSetting<String> = text("clearlist.buyAgainDismissedReceiptID", "")

        /** How often the add-bar tip has shown; it stops after 5 (ViewsListDetailView.swift:173, :466). */
        public val TIP_SHOWN_COUNT: AppSetting<Int> = whole("clearlist.tipShownCount", 0)

        /** When shake-to-suggest last fired, in seconds since 1970 (ViewsListDetailView.swift:152, :1624-1625). */
        public val SHAKE_LAST_TRIGGER: AppSetting<Double> = decimal("clearlist.shakeLastTrigger", 0.0)

        /** Shake suggestions closed in a row without adding one; 3 or more lengthens the cooldown (ViewsListDetailView.swift:153, :1623). */
        public val SHAKE_DISMISS_NO_ADD: AppSetting<Int> = whole("clearlist.shakeDismissNoAdd", 0)

        /** The list screen's AI tip was closed (ViewsListDetailView.swift:353, ViewsComponentsAIHintBanner.swift:22). */
        public val AI_HINT_LIST_DETAIL_DISMISSED: AppSetting<Boolean> = bool("clearlist.ai.hint.listdetail.dismissed", false)

        /** Analytics' AI tip was closed (ViewsAnalyticsView.swift:65, ViewsComponentsAIHintBanner.swift:22). */
        public val AI_HINT_ANALYTICS_DISMISSED: AppSetting<Boolean> = bool("clearlist.ai.hint.analytics.dismissed", false)

        /**
         * Photos already offered or turned down as receipts, oldest first, at most 300 (ServicesReceiptPhotoDetector.swift:41,
         * :226-244). Photo-library ids belong to this device's library, so they stay on it.
         */
        public val DISMISSED_RECEIPT_PHOTOS: AppSetting<List<String>> = stringList("clearlist.dismissedReceiptPhotos", backedUp = false)

        /** When the photo library was last checked for receipts (ServicesReceiptPhotoDetector.swift:42, :62, :130). This device only. */
        public val LAST_RECEIPT_DETECTION_DATE: AppSetting<Instant?> = instant("clearlist.lastReceiptDetectionDate", backedUp = false)

        /** Receipt photos turned down in a row; 5 or more slows checking to weekly (ServicesReceiptPhotoDetector.swift:43, :61). This device only. */
        public val RECEIPT_DISMISSAL_COUNT: AppSetting<Int> = whole("clearlist.receiptDismissalCount", 0, backedUp = false)

        /** Background location was asked for, so a refusal shows "Arrival Alerts Off" (ServicesLocationService.swift:29, :49, :76). This device only. */
        public val LOCATION_REQUESTED_ALWAYS: AppSetting<Boolean> = bool("clearlist.location.requestedAlways", false, backedUp = false)

        /** Every setting, in the order above. */
        public val ALL: List<AppSetting<*>> =
            listOf(
                APP_STYLE,
                COLOR_SCHEME,
                DEFAULT_ACCENT_HEX,
                CURRENCY_CODE,
                SHAKE_ENABLED,
                KEEP_SCREEN_ON,
                AUTO_DETECT_RECEIPTS,
                AI_ENABLED,
                AI_ADDING_ITEMS,
                AI_READING_LISTS,
                AI_READING_SPENDING,
                AI_CREATING_LISTS,
                AI_CHECKING_OFF,
                TRAVEL_DETECTION_ENABLED,
                DEFAULT_LIST_TYPE,
                SMART_SUGGESTIONS,
                SKIPPED_AUTH,
                PENDING_INVITE_TOKEN,
                OPEN_LIST_ID,
                NATIVE_GROCERY_LIST_ID,
                BUY_AGAIN_DISMISSED_RECEIPT_ID,
                TIP_SHOWN_COUNT,
                SHAKE_LAST_TRIGGER,
                SHAKE_DISMISS_NO_ADD,
                AI_HINT_LIST_DETAIL_DISMISSED,
                AI_HINT_ANALYTICS_DISMISSED,
                DISMISSED_RECEIPT_PHOTOS,
                LAST_RECEIPT_DETECTION_DATE,
                RECEIPT_DISMISSAL_COUNT,
                LOCATION_REQUESTED_ALWAYS,
            )

        private val byKey: Map<String, AppSetting<*>> by lazy { ALL.associateBy { it.key } }

        public fun forKey(key: String): AppSetting<*>? = byKey[key]

        private val CURRENCY_CODE_SHAPE = Regex("[A-Z]{3}")
        private val stringListSerializer = ListSerializer(String.serializer())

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

        /** A string array (iOS `stringArray(forKey:)`), kept as JSON text; unreadable text is an empty list. */
        private fun stringList(
            key: String,
            backedUp: Boolean,
        ) = AppSetting(
            key,
            emptyList(),
            backedUp,
            read = { stored ->
                (stored as? String)?.let {
                    try {
                        Json.decodeFromString(stringListSerializer, it)
                    } catch (_: SerializationException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            },
            write = { StoredValue.Text(Json.encodeToString(stringListSerializer, it)) },
        )

        /** A date (iOS `Date`), kept as ISO-8601 text, exact to the nanosecond; null when unset. */
        private fun instant(
            key: String,
            backedUp: Boolean,
        ) = AppSetting<Instant?>(
            key,
            null,
            backedUp,
            read = { stored ->
                (stored as? String)?.let {
                    try {
                        Instant.parse(it)
                    } catch (_: DateTimeParseException) {
                        null
                    }
                }
            },
            write = { it?.let { date -> StoredValue.Text(date.toString()) } },
        )
    }
}

/** [AppSettings] in memory, for tests and previews. Values are kept as [StoredValue]s, so they read back as the app's store would. */
public class InMemoryAppSettings : AppSettings {
    private val values = MutableStateFlow<Map<String, Any>>(emptyMap())

    override fun <T> get(setting: AppSetting<T>): T = setting.decode(values.value[setting.key])

    override fun <T> flow(setting: AppSetting<T>): Flow<T> = values.map { setting.decode(it[setting.key]) }.distinctUntilChanged()

    override suspend fun <T> set(
        setting: AppSetting<T>,
        value: T,
    ) {
        val stored = setting.encode(value)?.value
        values.update { if (stored == null) it - setting.key else it + (setting.key to stored) }
    }

    override suspend fun remove(setting: AppSetting<*>) {
        values.update { it - setting.key }
    }

    /** Stores [raw] exactly, of any type: what a damaged or older file could hold. */
    public fun putRaw(
        key: String,
        raw: Any,
    ) {
        values.update { it + (key to raw) }
    }
}

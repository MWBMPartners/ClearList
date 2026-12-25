package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every setting against iOS (inventory §5.23): its key, its default, the kind
 * of value stored, and whether it goes into backups. The Swift lines are cited
 * per row; `IosSettingsSourcesTest` checks the same against the Swift files.
 */
class AppSettingsTest {
    private data class Row(
        val default: Any?,
        val stored: KClass<out StoredValue>,
        val backedUp: Boolean = true,
    )

    private val expected: Map<String, Row> =
        mapOf(
            // UtilitiesStyle.swift:58, :95
            "clearlist.appStyle" to Row(AppStyle.NATIVE, StoredValue.Text::class),
            // ClearlistApp.swift:114, ViewsSettingsView.swift:20
            "clearlist.colorScheme" to Row(AppColorScheme.SYSTEM, StoredValue.Text::class),
            "clearlist.itemPictures" to Row(true, StoredValue.Bool::class),
            // ViewsSettingsView.swift:21, ViewsNewListSheet.swift:46
            "clearlist.defaultAccentHex" to Row("", StoredValue.Text::class),
            // UtilitiesCurrency.swift:45, :58
            "clearlist.currencyCode" to Row("GBP", StoredValue.Text::class),
            // ViewsSettingsView.swift:26-27
            "clearlist.shakeEnabled" to Row(true, StoredValue.Bool::class),
            "clearlist.keepScreenOn" to Row(true, StoredValue.Bool::class),
            // UtilitiesAISettings.swift:20-25, :36, :53; ViewsSettingsView.swift:70-86
            "clearlist.ai.enabled" to Row(false, StoredValue.Bool::class),
            "clearlist.ai.addingItems" to Row(true, StoredValue.Bool::class),
            "clearlist.ai.readingLists" to Row(true, StoredValue.Bool::class),
            "clearlist.ai.readingSpending" to Row(true, StoredValue.Bool::class),
            "clearlist.ai.creatingLists" to Row(true, StoredValue.Bool::class),
            "clearlist.ai.checkingOff" to Row(true, StoredValue.Bool::class),
            // ViewsSettingsView.swift:89
            "clearlist.travelDetectionEnabled" to Row(true, StoredValue.Bool::class),
            // UtilitiesWeather.swift:76-96 (M4 design §4.5)
            "clearlist.temperatureUnit" to Row(TemperatureUnit.AUTO, StoredValue.Text::class),
            // ViewsSettingsView.swift:30, ViewsNewListSheet.swift:44-45
            "clearlist.defaultListType" to Row(ListType.GROCERY, StoredValue.Text::class),
            // ViewsSettingsView.swift:31
            "clearlist.smartSuggestions" to Row(true, StoredValue.Bool::class),
            // UtilitiesCrossOut.swift:18-27
            "clearlist.crossOutGesture" to Row(CrossOutGesture.DOUBLE_TAP, StoredValue.Text::class),
            // M5 (ServicesTripPlanEdits.swift:16, ViewsSettingsView.swift:33).
            "clearlist.trip.shiftLaterPlans" to Row(true, StoredValue.Bool::class),
            // M6 (ViewsTravelGap.swift `TravelGapSlot`, ViewsSettingsView.swift:40).
            "clearlist.trip.defaultTravelMode" to Row(TravelMode.WALK, StoredValue.Text::class),
            // M9a (ServicesNowNext.swift:25, ViewsSettingsView.swift:35): Settings ▸ Lists ▸ Leave Reminders, on by default.
            "clearlist.trip.leaveReminders" to Row(true, StoredValue.Bool::class),
            // ClearlistApp.swift:118
            "clearlist.skippedAuth" to Row(false, StoredValue.Bool::class),
            // ClearlistApp.swift:81
            "clearlist.pendingInviteToken" to Row("", StoredValue.Text::class, backedUp = false),
            // PendingInviteStore.swift (the moment the token was stored, seconds since 1970).
            "clearlist.pendingInviteSavedAt" to Row(0L, StoredValue.Wide::class, backedUp = false),
            // UtilitiesAttentionInvites.swift `DismissedInvites` (V2's Groups tab).
            "clearlist.v2.dismissedInvites" to Row("", StoredValue.Text::class, backedUp = false),
            // ContentView.swift:33
            "clearlist.openToday" to Row(false, StoredValue.Bool::class, backedUp = false),
            "clearlist.openListID" to Row("", StoredValue.Text::class, backedUp = false),
            // M7: ClearlistApp.swift:53, ViewsListDetailView.swift:178 (the bill a bill alert opens); ViewsBillsListView.swift:218-230
            // (the dismissed pick banners, a string array on iOS).
            // Widgets P2 (docs/widgets/DESIGN.md W21): what a widget link asks of the list it opens, and the surfaces it opens; one-shot.
            "clearlist.openListAction" to Row("", StoredValue.Text::class, backedUp = false),
            "clearlist.openReceiptScanner" to Row(false, StoredValue.Bool::class, backedUp = false),
            "clearlist.openInboxLink" to Row(false, StoredValue.Bool::class, backedUp = false),
            "clearlist.openGroupID" to Row("", StoredValue.Text::class, backedUp = false),
            "clearlist.openBillID" to Row("", StoredValue.Text::class, backedUp = false),
            // M9a: ServicesNowNext.swift:28, ClearlistApp.swift (a reminder's tap) and ContentView.swift (a link's): the trip day to open.
            "clearlist.openTripDay" to Row("", StoredValue.Text::class, backedUp = false),
            // UtilitiesShellTab.swift `V2Flags.shellKey` and `StartScreen.key`; UtilitiesHomeFeed.swift `HomeFeedPrefs.key`.
            "clearlist.v2.shell" to Row(false, StoredValue.Bool::class),
            "clearlist.v2.startScreen" to Row(StartScreen.LISTS, StoredValue.Text::class),
            "clearlist.v2.homeFeed" to Row("", StoredValue.Text::class),
            // ViewsProjectPage.swift:32, :477.
            "clearlist.v2.projectSuggestionsHidden" to Row("", StoredValue.Text::class),
            "clearlist.v2.projectRestoreDismissed" to Row("", StoredValue.Text::class),
            // M8: ClearlistApp.swift AlertRoute.openSettlementKey (the payment a settlement alert opens, written before openListID).
            "clearlist.openSettlementID" to Row("", StoredValue.Text::class, backedUp = false),
            "clearlist.dismissedBillBanners" to Row("", StoredValue.Text::class),
            // ContentView.swift:19
            "clearlist.nativeGroceryListID" to Row("", StoredValue.Text::class),
            // ViewsHomeView.swift:121
            "clearlist.buyAgainDismissedReceiptID" to Row("", StoredValue.Text::class),
            // ViewsListDetailView.swift:164-165, :205
            "clearlist.tipShownCount" to Row(0, StoredValue.Whole::class),
            "clearlist.shakeLastTrigger" to Row(0.0, StoredValue.Decimal::class),
            "clearlist.shakeDismissNoAdd" to Row(0, StoredValue.Whole::class),
            // ViewsComponentsAIHintBanner.swift:22, with the keys from ViewsListDetailView.swift:352 and ViewsAnalyticsView.swift:72
            "clearlist.ai.hint.listdetail.dismissed" to Row(false, StoredValue.Bool::class),
            "clearlist.ai.hint.analytics.dismissed" to Row(false, StoredValue.Bool::class),
            // M9a: ServicesNowNext.swift:26, ViewsLeavePromptCard.swift:20 ("Not Now" on the "Know when to leave" card).
            "clearlist.trip.leavePromptDismissed" to Row(false, StoredValue.Bool::class, backedUp = false),
            // ServicesLocationService.swift:48, :103
            "clearlist.location.requestedAlways" to Row(false, StoredValue.Bool::class, backedUp = false),
        )

    /** A value of [setting]'s type that isn't its default, to store and read back. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> other(setting: AppSetting<T>): T =
        when (val default = setting.default) {
            is Boolean -> !default
            is Int -> default + 7
            is Long -> default + 7
            is Double -> 1_761_652_800.25
            is AppStyle -> AppStyle.COMPACT
            is AppColorScheme -> AppColorScheme.DARK
            is ListType -> ListType.PACKING
            is CrossOutGesture -> CrossOutGesture.LONG_PRESS
            is TemperatureUnit -> TemperatureUnit.FAHRENHEIT
            is TravelMode -> TravelMode.TRANSIT
            is StartScreen -> StartScreen.HOME
            is List<*> -> listOf("A1", "b/2", "🧾")
            null -> Instant.parse("2026-10-28T09:15:30.123456789Z")
            else ->
                when (setting) {
                    AppSetting.CURRENCY_CODE -> "EUR"
                    AppSetting.DEFAULT_ACCENT_HEX -> "#FF9500"
                    else -> "1C5B7C3E-0A2B-4D4E-9F60-7A8B9C0D1E2F"
                }
        } as T

    private fun <T> storedOther(setting: AppSetting<T>): StoredValue? = setting.encode(other(setting))

    @Test
    fun `every setting has the iOS key, default and stored type`() {
        val keys = AppSetting.ALL.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "keys are unique")
        assertEquals(expected.keys, keys.toSet())
        for (setting in AppSetting.ALL) {
            val row = expected.getValue(setting.key)
            assertEquals(row.default, setting.default, setting.key)
            assertEquals(row.backedUp, setting.backedUp, setting.key)
            val stored = storedOther(setting) ?: error("${setting.key} stores nothing")
            assertEquals(row.stored, stored::class, setting.key)
            assertEquals(setting, AppSetting.forKey(setting.key))
        }
        assertNull(AppSetting.forKey("clearlist.unknown"))
    }

    @Test
    fun `every value reads back as it was set`() =
        runTest {
            val settings = InMemoryAppSettings()
            for (setting in AppSetting.ALL) {
                assertEquals(setting.default, settings[setting], setting.key)
                @Suppress("UNCHECKED_CAST")
                val typed = setting as AppSetting<Any?>
                val value = other(typed)
                settings.set(typed, value)
                assertEquals(value, settings[typed], setting.key)
                settings.remove(setting)
                assertEquals(setting.default, settings[setting], setting.key)
            }
        }

    @Test
    fun `a value of another type reads as the iOS default`() {
        val settings = InMemoryAppSettings()
        for (setting in AppSetting.ALL) {
            // Of each stored kind, one that this setting doesn't store.
            val wrong: Any =
                when (storedOther(setting)) {
                    is StoredValue.Bool -> "true"
                    is StoredValue.Whole -> 3.0
                    is StoredValue.Wide -> "3"
                    is StoredValue.Decimal -> 3
                    is StoredValue.Text -> true
                    null -> error("unreachable")
                }
            settings.putRaw(setting.key, wrong)
            assertEquals(setting.default, settings[setting], setting.key)
        }
    }

    @Test
    fun `a value no setting can hold reads as the iOS default`() {
        fun <T> AppSetting<T>.reading(raw: Any): T = InMemoryAppSettings().also { it.putRaw(key, raw) }[this]

        // `AppStyle(rawValue:) ?? .native` (UtilitiesStyle.swift:95); "ledger" is real.
        assertEquals(AppStyle.NATIVE, AppSetting.APP_STYLE.reading("neon"))
        assertEquals(AppStyle.NATIVE, AppSetting.APP_STYLE.reading("Native"))
        assertEquals(AppStyle.LEDGER, AppSetting.APP_STYLE.reading("ledger"))
        // Anything but "light" or "dark" follows the system (ClearlistApp.swift:89-95).
        assertEquals(AppColorScheme.SYSTEM, AppSetting.COLOR_SCHEME.reading("sepia"))
        assertEquals(AppColorScheme.DARK, AppSetting.COLOR_SCHEME.reading("dark"))
        // `ListType(rawValue:) ?? .grocery` (ViewsNewListSheet.swift:44-45): not ListType.fromRaw's General.
        assertEquals(ListType.GROCERY, AppSetting.DEFAULT_LIST_TYPE.reading("shopping"))
        assertEquals(ListType.GENERAL, AppSetting.DEFAULT_LIST_TYPE.reading("general"))
        // Empty is GBP (UtilitiesCurrency.swift:56-58); so is anything that isn't an ISO 4217 code.
        assertEquals("GBP", AppSetting.CURRENCY_CODE.reading(""))
        assertEquals("GBP", AppSetting.CURRENCY_CODE.reading("euro"))
        assertEquals("GBP", AppSetting.CURRENCY_CODE.reading("eur"))
        assertEquals("JPY", AppSetting.CURRENCY_CODE.reading("JPY"))
        // A hex `Color(hex:)` can read is kept (3, 6 or 8 digits; UtilitiesExtensions.swift:54-68); other text is Auto.
        assertEquals("#FF9500", AppSetting.DEFAULT_ACCENT_HEX.reading("#FF9500"))
        assertEquals("#abc", AppSetting.DEFAULT_ACCENT_HEX.reading("#abc"))
        assertEquals("#80FF9500", AppSetting.DEFAULT_ACCENT_HEX.reading("#80FF9500"))
        assertEquals("", AppSetting.DEFAULT_ACCENT_HEX.reading("#GG9500"))
        assertEquals("", AppSetting.DEFAULT_ACCENT_HEX.reading("#FF95"))
        // Numbers that aren't finite.
        assertEquals(0.0, AppSetting.SHAKE_LAST_TRIGGER.reading(Double.NaN))
        assertEquals(0.0, AppSetting.SHAKE_LAST_TRIGGER.reading(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `an invite time is stored as a long, and an older int still reads`() {
        val setting = AppSetting.PENDING_INVITE_SAVED_AT
        val past2038 = 4_102_444_800L
        assertEquals(0L, setting.default)
        assertEquals(StoredValue.Wide(past2038), setting.encode(past2038))
        assertEquals(1_700_000_000L, setting.decode(1_700_000_000))
        assertEquals(past2038, setting.decode(past2038))
        assertEquals(0L, setting.decode("1700000000"))
    }

    /** iOS `CrossOutModelTests.crossOutGestureDefaultsToDoubleTap` (CrossOutTests.swift:591-600), as the setting reads it. */
    @Test
    fun `cross out gesture defaults to double tap`() {
        fun reading(raw: Any): CrossOutGesture =
            InMemoryAppSettings().also { it.putRaw("clearlist.crossOutGesture", raw) }[AppSetting.CROSS_OUT_GESTURE]

        assertEquals("clearlist.crossOutGesture", AppSetting.CROSS_OUT_GESTURE.key)
        assertEquals(CrossOutGesture.DOUBLE_TAP, InMemoryAppSettings()[AppSetting.CROSS_OUT_GESTURE])
        assertEquals(CrossOutGesture.DOUBLE_TAP, reading(""))
        assertEquals(CrossOutGesture.DOUBLE_TAP, reading("bogus"))
        assertEquals(CrossOutGesture.DOUBLE_TAP, reading("DoubleTap"))
        assertEquals(CrossOutGesture.DOUBLE_TAP, reading("doubleTap"))
        assertEquals(CrossOutGesture.LONG_PRESS, reading("longPress"))
        assertEquals(StoredValue.Text("longPress"), AppSetting.CROSS_OUT_GESTURE.encode(CrossOutGesture.LONG_PRESS))
        assertTrue(AppSetting.CROSS_OUT_GESTURE.backedUp)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a flow gives the value now, then each change once`() =
        runTest {
            val settings = InMemoryAppSettings()
            val seen = mutableListOf<AppStyle>()
            val collecting =
                launch(UnconfinedTestDispatcher(testScheduler)) { settings.flow(AppSetting.APP_STYLE).toList(seen) }
            settings.set(AppSetting.APP_STYLE, AppStyle.TINT)
            settings.set(AppSetting.APP_STYLE, AppStyle.TINT)
            // Other settings changing don't repeat it.
            settings.set(AppSetting.KEEP_SCREEN_ON, false)
            settings.set(AppSetting.APP_STYLE, AppStyle.SOFT)
            settings.remove(AppSetting.APP_STYLE)
            collecting.cancel()
            assertEquals(listOf(AppStyle.NATIVE, AppStyle.TINT, AppStyle.SOFT, AppStyle.NATIVE), seen)
        }

    @Test
    fun `only what names this device's own things stays out of backups`() {
        assertEquals(
            setOf(
                "clearlist.pendingInviteToken",
                "clearlist.pendingInviteSavedAt",
                "clearlist.v2.dismissedInvites",
                // V2's "Show today" shortcut, one-shot (G9).
                "clearlist.openToday",
                "clearlist.openListID",
                // Widgets P2: what a widget link asks of the list it opens, and the surfaces it opens, one-shot.
                "clearlist.openListAction",
                "clearlist.openReceiptScanner",
                "clearlist.openInboxLink",
                "clearlist.openGroupID",
                // The bill a bill alert opens (M7), one-shot as the list is.
                "clearlist.openBillID",
                // M9a: the trip day a tap opens, one-shot; the "Know when to leave" card's dismissal, for this device.
                "clearlist.openTripDay",
                "clearlist.trip.leavePromptDismissed",
                // The payment a settlement alert opens (M8), one-shot too.
                "clearlist.openSettlementID",
                "clearlist.location.requestedAlways",
            ),
            AppSetting.ALL
                .filterNot { it.backedUp }
                .map { it.key }
                .toSet(),
        )
        // Every Settings-screen choice moves with the app's data, as iOS restores UserDefaults.
        assertTrue(AppSetting.ALL.take(17).all { it.backedUp })
    }

    // P1-M2: the smart-filing opt-in is the signed-in account's, so a backup or a new phone never carries it.
    @Test
    fun `the smart filing switch is not backed up and is off by default`() {
        assertFalse(AppSetting.INBOX_SMART_FILING.backedUp)
        assertFalse(AppSetting.INBOX_SMART_FILING.default)
    }

    // V1's text until the server says otherwise for this account, on this phone.
    @Test
    fun `reading in blocks is not backed up and is off by default`() {
        assertFalse(AppSetting.INBOX_UNIVERSAL.backedUp)
        assertFalse(AppSetting.INBOX_UNIVERSAL.default)
    }
}

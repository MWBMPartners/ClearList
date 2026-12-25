package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.ReceiptAiSettings
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAlertsSettings
import com.mwbm.clearlist.core.data.SuggestionTallyStore
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.data.UnassignedListsBackup
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.featureslogic.ListsTextExport
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import javax.inject.Inject

/** ClearList V2 Preview: shown only in a build that offers it. */
@Immutable
public data class V2Rows(
    val isOffered: Boolean = false,
    val isOn: Boolean = false,
    val start: StartScreen = StartScreen.LISTS,
)

/**
 * Settings ▸ Ask ClearList (iOS `AskSettingsSection`): there once there's an agreement to withdraw. Withdrawing works
 * while Ask is off.
 */
@Immutable
public data class AskRows(
    val agreed: Boolean = false,
    val message: Message? = null,
    val isWithdrawing: Boolean = false,
) {
    public enum class Message { WITHDRAWN, FAILED }

    val isShown: Boolean get() = agreed || message != null
}

/**
 * What Settings shows (iOS `SettingsView`'s `@AppStorage` values and account state, ViewsSettingsView.swift:15-113):
 * every setting it binds, as [AppSettings] holds it now, and the account section.
 */
@Immutable
public data class SettingsState(
    val style: AppStyle = AppSetting.APP_STYLE.default,
    val v2: V2Rows = V2Rows(),
    val ask: AskRows = AskRows(),
    val colorScheme: AppColorScheme = AppSetting.COLOR_SCHEME.default,
    /** "" is Auto: a new list takes its kind's colour. */
    val defaultAccentHex: String = AppSetting.DEFAULT_ACCENT_HEX.default,
    val currencyCode: String = AppSetting.CURRENCY_CODE.default,
    val defaultListType: ListType = AppSetting.DEFAULT_LIST_TYPE.default,
    /** Lists ▸ Cross Out With (iOS `crossOutGestureRaw`, ViewsSettingsView.swift:769). */
    val crossOutGesture: CrossOutGesture = AppSetting.CROSS_OUT_GESTURE.default,
    /** Lists ▸ Default Travel Mode (iOS `defaultTravelMode`, ViewsSettingsView.swift:34; holiday plan M6). */
    val defaultTravelMode: TravelMode = AppSetting.DEFAULT_TRAVEL_MODE.default,
    /** Travel ▸ Temperature (iOS `temperatureUnitRaw`, ViewsSettingsView.swift:90). */
    val temperatureUnit: TemperatureUnit = AppSetting.TEMPERATURE_UNIT.default,
    /** Each switch Settings shows, on or off. */
    val switches: Map<AppSetting<Boolean>, Boolean> = SettingsViewModel.SWITCHES.associateWith { it.default },
    val account: AccountRows = AccountRows(),
    val alerts: AlertRows = AlertRows(),
    val data: DataRows = DataRows(),
    val receiptAi: ReceiptAiRows = ReceiptAiRows(),
    /** Scan Calendar Now's "Calendar Scan Complete": how many new trips it found, while the alert is up. */
    val travelScanFound: Int? = null,
) {
    public fun isOn(switch: AppSetting<Boolean>): Boolean = switches[switch] ?: switch.default

    /**
     * Receipt AI's green "Active" (iOS `ClaudeReceiptService.isConfigured`): receipts can be read with AI, through the
     * account's free scans signed in, or with a saved personal key.
     */
    val isReceiptAiActive: Boolean get() = account.isSignedIn || receiptAi.hasSavedKey

    /** AI & Automation's five switches show only while its master switch is on (ViewsSettingsView.swift:683). */
    val showsAiPermissions: Boolean get() = isOn(AiSettings.MASTER)
}

/**
 * Settings ▸ Account (ViewsSettingsView.swift:275-360): signed in, the display name being edited beside the saved
 * one, saving, saved, and the last error; signed out, only the Sign In prompt.
 */
@Immutable
public data class AccountRows(
    val isSignedIn: Boolean = false,
    /** The display-name field, capped at the server's 60 characters as it's typed. */
    val nameDraft: String = "",
    /** The profile's name once read or saved; null while unknown. */
    val savedName: String? = null,
    val isSavingName: Boolean = false,
    /** The green tick in Save's place, until the name is edited again. */
    val nameSaved: Boolean = false,
    /** The last failure (a save, a sign-out), in red under the field. */
    val error: String? = null,
    /**
     * A deletion the server hasn't confirmed (ViewsSettingsView.swift:333-339): Sign Out is off, and Resume Account
     * Deletion shows with its note, until it's retried.
     */
    val deletionPending: Boolean = false,
) {
    /** Sign Out is off while a deletion is pending (:321). */
    val signOutBlocked: Boolean get() = deletionPending

    /** The name Save sends: iOS trims `.whitespacesAndNewlines`. */
    val trimmedName: String get() = nameDraft.trim()

    /** Save is off for a blank name or the one already saved (ViewsSettingsView.swift:307). */
    val canSaveName: Boolean get() = trimmedName.isNotEmpty() && trimmedName != (savedName ?: "")
}

/**
 * Settings ▸ Shared List Alerts (iOS `ListAlertsSection`, ViewsComponentsListAlertsSection.swift): shown signed in
 * (ViewsSettingsView.swift:122), its two switches off until the account's choices have been read, and whether the read
 * or the last save failed.
 */
@Immutable
public data class AlertRows(
    val isShown: Boolean = false,
    val prefs: ListAlertPrefs = ListAlertPrefs.DEFAULT,
    val loaded: Boolean = false,
    val loadFailed: Boolean = false,
    val saveFailed: Boolean = false,
)

/**
 * Settings ▸ Learned Shopping Routes and Data (ViewsSettingsView.swift:478-549, :807-861, :942-981): the routes this
 * device has learned, the purchase history's check-offs, and the lists Export All Lists writes out.
 */
@Immutable
public data class DataRows(
    /** Most recently updated first. */
    val routes: List<LearnedRoutes.Row> = emptyList(),
    /** The records list check-offs left (iOS `historyCount`): what quantity and item suggestions learn from. */
    val historyCount: Int = 0,
    /** Cleared while Settings shows (iOS `historyCleared`): "Cleared" in place of "Empty". */
    val historyCleared: Boolean = false,
    /** Every list this account sees, archived lists and templates too (iOS `allLists`). */
    val listCount: Int = 0,
    /** Export All Lists' text, for the share sheet (iOS `listsExport`); null once handed over. */
    val listsExport: String? = null,
) {
    /** Clear Purchase History is off with nothing to clear (ViewsSettingsView.swift:824). */
    val canClearHistory: Boolean get() = historyCount > 0

    /** Export All Lists is off without a list (:799). */
    val canExportLists: Boolean get() = listCount > 0
}

/**
 * Settings ▸ Receipt AI (ViewsSettingsView.swift:586-673): the month's AI scans, and the personal Anthropic key's field
 * and saving.
 */
@Immutable
public data class ReceiptAiRows(
    /** The signed-in account's allowance once the server has reported it (iOS `scanAllowance.current`); null hides the row. */
    val balance: ScanBalance? = null,
    /** The key field (iOS `anthropicAPIKey`): the saved key as Settings opens, masked, then what's typed. */
    val keyDraft: String = "",
    /** A personal key is stored. */
    val hasSavedKey: Boolean = false,
    /** "Saved" (a green tick beside it) in Save Key's place, for two seconds after a save (iOS `apiKeySaved`). */
    val keySaved: Boolean = false,
    /** This account's "Continue" on the AI scan notice is remembered, so "Forget AI Scan Choice" shows (OWNER REVIEW). */
    val aiChoiceRemembered: Boolean = false,
) {
    /** Save Key is off while the field is blank (iOS trims `.whitespaces`). */
    val canSaveKey: Boolean get() = AnthropicKeyStore.trimmed(keyDraft) != null

    /** The field's clear button shows once anything is in it (iOS `!anthropicAPIKey.isEmpty`). */
    val canClearKey: Boolean get() = keyDraft.isNotEmpty()
}

/**
 * Settings' view model (iOS `SettingsView`): each row writes its setting the moment it changes, as `@AppStorage`
 * does, and every screen reading that setting follows at once (a new style restyles the app while Settings is still
 * open). A write finishes even if Settings closes as it's made. The account's name and Sign Out go through
 * [SettingsAccount], on the app's scope; the learned routes, the purchase history and the lists come from the stores
 * the rest of the app writes, and follow them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
public class SettingsViewModel
    @Inject
    constructor(
        private val settings: AppSettings,
        private val account: SettingsAccount,
        private val alerts: SharedListAlertsSettings,
        private val aisleMemory: AisleMemoryStore,
        private val history: PurchaseHistoryStore,
        private val lists: ListStore,
        private val receiptAi: ReceiptAiSettings,
        private val unassignedLists: UnassignedListsBackup,
        private val travel: TravelDetectionService,
        private val v2Switch: V2Switch = V2Switch(settings, isOffered = false),
        private val asks: AskClients = AskClients { null },
    ) : ViewModel() {
        public companion object {
            /** Every switch Settings shows, in its order (Shopping, Features, AI & Automation, Travel, Lists). */
            public val SWITCHES: List<AppSetting<Boolean>> =
                listOf(
                    AppSetting.ITEM_PICTURES,
                    AppSetting.SHAKE_ENABLED,
                    AppSetting.KEEP_SCREEN_ON,
                    AiSettings.MASTER,
                ) + AiSettings.PERMISSIONS +
                    listOf(
                        AppSetting.TRAVEL_DETECTION_ENABLED,
                        AppSetting.SMART_SUGGESTIONS,
                        AppSetting.SHIFT_LATER_PLANS,
                        // M9a: Leave Reminders (ViewsSettingsView.swift:782).
                        AppSetting.LEAVE_REMINDERS,
                    )

            /** How long "Saved" shows (iOS `asyncAfter(deadline: .now() + 2)`). */
            internal const val KEY_SAVED_MILLIS: Long = 2_000

            /** The settings Settings binds: the 16 of iOS's on-screen 17 Android has (Find Receipts in Photos is iPhone-only). */
            internal val BOUND: List<AppSetting<*>> =
                listOf(
                    AppSetting.APP_STYLE,
                    AppSetting.COLOR_SCHEME,
                    AppSetting.DEFAULT_ACCENT_HEX,
                    AppSetting.CURRENCY_CODE,
                    AppSetting.DEFAULT_LIST_TYPE,
                    AppSetting.CROSS_OUT_GESTURE,
                    AppSetting.DEFAULT_TRAVEL_MODE,
                    AppSetting.TEMPERATURE_UNIT,
                ) + SWITCHES
        }

        private val mutableState = MutableStateFlow(SettingsState(account = AccountRows()).withSettings())
        public val state: StateFlow<SettingsState> = mutableState.asStateFlow()

        init {
            viewModelScope.launch {
                val bound = BOUND + listOf(AppSetting.V2_SHELL, AppSetting.V2_START_SCREEN)
                merge(*bound.map { settings.flow(it) }.toTypedArray()).collect { mutableState.update { it.withSettings() } }
            }
            // Receipt AI: the allowance as reported, asked again as Settings opens; the saved key into the field.
            viewModelScope.launch {
                settings
                    .flow(AppSetting.V2_SHELL)
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { loadAsk() }
            }
            viewModelScope.launch { receiptAi.balance.collect { balance -> updateReceiptAi { it.copy(balance = balance) } } }
            receiptAi.refreshAllowance()
            updateReceiptAi { it.copy(aiChoiceRemembered = receiptAi.isAiChoiceRemembered()) }
            viewModelScope.launch {
                val key = receiptAi.savedKey()
                updateReceiptAi { it.copy(keyDraft = it.keyDraft.ifEmpty { key.orEmpty() }, hasSavedKey = key != null) }
            }
            // Learned Shopping Routes and Data follow the stores, as iOS's `@Query`s do.
            viewModelScope.launch {
                aisleMemory.layouts().collect { layouts -> updateData { it.copy(routes = LearnedRoutes.rows(layouts)) } }
            }
            viewModelScope.launch { history.checkOffCount().collect { count -> updateData { it.copy(historyCount = count) } } }
            viewModelScope.launch {
                account.account
                    .map { it.lease.scope }
                    .distinctUntilChanged()
                    .flatMapLatest(::visibleLists)
                    .collect { visible -> updateData { it.copy(listCount = visible.size) } }
            }
            // A deletion starting, refused or confirmed shows at once (iOS's `@Published` pending proof).
            viewModelScope.launch {
                account.pendingAccountDeletion.collect { pending ->
                    mutableState.update { it.copy(account = it.account.copy(deletionPending = pending)) }
                }
            }
            viewModelScope.launch {
                account.account.map { it.isAuthenticated }.distinctUntilChanged().collect { signedIn ->
                    mutableState.update {
                        it.copy(
                            account =
                                it.account.copy(
                                    isSignedIn = signedIn,
                                    savedName = account.savedDisplayName,
                                ),
                        )
                    }
                    mutableState.update { it.copy(alerts = AlertRows(isShown = signedIn), ask = AskRows()) }
                    if (signedIn) viewModelScope.launch { loadAsk() }
                    if (signedIn) viewModelScope.launch { loadAlerts() }
                    // iOS `.task`: the profile's name, into the field unless something was typed meanwhile.
                    if (signedIn) {
                        val name = account.loadDisplayName()
                        mutableState.update {
                            val rows = it.account
                            it.copy(
                                account =
                                    rows.copy(
                                        savedName = account.savedDisplayName,
                                        nameDraft = rows.nameDraft.ifEmpty { name.orEmpty() },
                                    ),
                            )
                        }
                    }
                }
            }
        }

        private fun SettingsState.withSettings(): SettingsState =
            copy(
                style = settings[AppSetting.APP_STYLE],
                colorScheme = settings[AppSetting.COLOR_SCHEME],
                defaultAccentHex = settings[AppSetting.DEFAULT_ACCENT_HEX],
                currencyCode = settings[AppSetting.CURRENCY_CODE],
                defaultListType = settings[AppSetting.DEFAULT_LIST_TYPE],
                crossOutGesture = settings[AppSetting.CROSS_OUT_GESTURE],
                temperatureUnit = settings[AppSetting.TEMPERATURE_UNIT],
                defaultTravelMode = settings[AppSetting.DEFAULT_TRAVEL_MODE],
                switches = SWITCHES.associateWith { settings[it] },
                v2 = V2Rows(v2Switch.isOffered, v2Switch.isOn, settings[AppSetting.V2_START_SCREEN]),
            )

        private suspend fun loadAsk() {
            if (!v2Switch.isOn) return
            val client = asks.current() ?: return
            try {
                val status = client.status()
                mutableState.update { it.copy(ask = it.ask.copy(agreed = status.consent)) }
            } catch (_: AskFailure) {
                // Nothing to show without an answer; it's asked again next time Settings opens.
            }
        }

        /** Ask ClearList ▸ Withdraw Agreement. */
        public fun withdrawAsk() {
            val client = asks.current() ?: return
            if (state.value.ask.isWithdrawing) return
            mutableState.update { it.copy(ask = it.ask.copy(isWithdrawing = true)) }
            viewModelScope.launch {
                val rows =
                    try {
                        AskRows(agreed = client.consent(version = null).consent, message = AskRows.Message.WITHDRAWN)
                    } catch (_: AskFailure) {
                        state.value.ask.copy(message = AskRows.Message.FAILED, isWithdrawing = false)
                    }
                mutableState.update { it.copy(ask = rows) }
            }
        }

        /** ClearList V2 Preview ▸ New Home and Groups. */
        public fun setV2Shell(on: Boolean): Unit = write(AppSetting.V2_SHELL, on)

        public fun setStartScreen(screen: StartScreen): Unit = write(AppSetting.V2_START_SCREEN, screen)

        public fun setStyle(style: AppStyle): Unit = write(AppSetting.APP_STYLE, style)

        public fun setColorScheme(scheme: AppColorScheme): Unit = write(AppSetting.COLOR_SCHEME, scheme)

        /** A colour hex from the presets, or "" for Auto. */
        public fun setDefaultAccent(hex: String): Unit = write(AppSetting.DEFAULT_ACCENT_HEX, hex)

        public fun setCurrency(code: String): Unit = write(AppSetting.CURRENCY_CODE, code)

        public fun setDefaultListType(type: ListType): Unit = write(AppSetting.DEFAULT_LIST_TYPE, type)

        public fun setCrossOutGesture(gesture: CrossOutGesture): Unit = write(AppSetting.CROSS_OUT_GESTURE, gesture)

        public fun setTemperatureUnit(unit: TemperatureUnit): Unit = write(AppSetting.TEMPERATURE_UNIT, unit)

        public fun setDefaultTravelMode(mode: TravelMode): Unit = write(AppSetting.DEFAULT_TRAVEL_MODE, mode)

        public fun setSwitch(
            switch: AppSetting<Boolean>,
            on: Boolean,
        ) {
            require(switch in SWITCHES) { "$switch isn't a Settings switch" }
            write(switch, on)
        }

        /**
         * Travel ▸ Scan Calendar Now (ViewsSettingsView.swift:723-731): the next 60 days' trips never suggested before
         * are kept for Home's card, finished even if Settings closes, and "Calendar Scan Complete" says how many.
         */
        public fun scanCalendarNow() {
            viewModelScope.launch {
                val found = withContext(NonCancellable) { travel.scanAndSave() }
                mutableState.update { it.copy(travelScanFound = found) }
            }
        }

        /** "Calendar Scan Complete" ▸ OK. */
        public fun travelScanSeen() {
            mutableState.update { it.copy(travelScanFound = null) }
        }

        /** The display-name field changed: capped at 60 characters, as the server takes no more; the tick goes. */
        public fun editName(text: String) {
            val capped = ServerBounds.text(text, DisplayNames.MAX_LENGTH)
            mutableState.update { it.copy(account = it.account.copy(nameDraft = capped, nameSaved = false)) }
        }

        /** Save: the trimmed name to the profile and every membership; the tick once saved, else the error. */
        public fun saveName() {
            val rows = state.value.account
            if (!rows.canSaveName || rows.isSavingName) return
            mutableState.update { it.copy(account = it.account.copy(isSavingName = true, error = null)) }
            val saving = account.saveDisplayName(rows.trimmedName)
            viewModelScope.launch {
                val error = saving.await()
                mutableState.update {
                    it.copy(
                        account =
                            it.account.copy(
                                isSavingName = false,
                                nameSaved = error == null,
                                savedName = account.savedDisplayName,
                                error = error,
                            ),
                    )
                }
            }
        }

        /**
         * Sign Out, once confirmed: this phone stops getting the account's alerts, then the account signs out and the
         * app rebuilds for nobody, Settings with it. A refusal shows under the name field.
         */
        public fun signOut() {
            val signingOut = account.signOut()
            viewModelScope.launch {
                val error = signingOut.await() ?: return@launch
                mutableState.update { it.copy(account = it.account.copy(error = error)) }
            }
        }

        /**
         * "Back up unassigned personal lists?" ▸ Back Up to This Account (ViewsSettingsView.swift:199-209): the lists
         * made signed out become this account's and the backup sends them; a refusal shows under the name field, as iOS's
         * `displayNameError`. It finishes even if Settings closes.
         */
        public fun backUpUnassignedLists() {
            val backingUp = unassignedLists.run()
            viewModelScope.launch {
                val error = backingUp.await() ?: return@launch
                mutableState.update { it.copy(account = it.account.copy(error = error)) }
            }
        }

        /** Shared List Alerts' `.task`: the account's choices from the server; the switches stay off if they can't be read. */
        private suspend fun loadAlerts() {
            val prefs =
                try {
                    alerts.load()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    mutableState.update { it.copy(alerts = it.alerts.copy(loadFailed = true)) }
                    return
                }
            mutableState.update { it.copy(alerts = it.alerts.copy(prefs = prefs, loaded = true)) }
        }

        /** "Items Given to Me". */
        public fun setItemsGiven(on: Boolean): Unit = setAlertPrefs { it.copy(itemsGiven = on) }

        /** "Items Others Collect". */
        public fun setItemsCollected(on: Boolean): Unit = setAlertPrefs { it.copy(itemsCollected = on) }

        /**
         * A switch changed (iOS `binding(_:)`): shown at once and saved; the server's answer then shows, or if it
         * couldn't be saved, the choices as they were with "Couldn't save that." The save finishes even if Settings goes.
         */
        private fun setAlertPrefs(change: (ListAlertPrefs) -> ListAlertPrefs) {
            val rows = state.value.alerts
            if (!rows.loaded) return
            val previous = rows.prefs
            val wanted = change(previous)
            if (wanted == previous) return
            mutableState.update { it.copy(alerts = it.alerts.copy(prefs = wanted)) }
            val saving = alerts.save(wanted)
            viewModelScope.launch {
                val saved = saving.await()
                mutableState.update {
                    it.copy(alerts = it.alerts.copy(prefs = saved ?: previous, saveFailed = saved == null))
                }
            }
        }

        /** Notifications are allowed now: this device registers for the account's alerts (iOS `enable(prompting: true)`). */
        public fun notificationsAllowed(): Unit = alerts.notificationsAllowed()

        private var keySavedTick: Job? = null

        /** The Anthropic key field changed. */
        public fun editKey(text: String): Unit = updateReceiptAi { it.copy(keyDraft = text) }

        /** Save Key (iOS `saveAPIKey`): what's typed, trimmed, then "Saved" for two seconds; nothing if it couldn't be stored. */
        public fun saveKey(): Unit = storeKey(state.value.receiptAi.keyDraft)

        /** The field's clear button: the field emptied and the saved key removed, "Saved" as Save Key shows it. */
        public fun clearKey() {
            updateReceiptAi { it.copy(keyDraft = "") }
            storeKey("")
        }

        private fun storeKey(entered: String) {
            viewModelScope.launch {
                if (!receiptAi.saveKey(entered)) return@launch
                updateReceiptAi { it.copy(hasSavedKey = AnthropicKeyStore.trimmed(entered) != null, keySaved = true) }
                keySavedTick?.cancel()
                keySavedTick =
                    viewModelScope.launch {
                        delay(KEY_SAVED_MILLIS)
                        updateReceiptAi { it.copy(keySaved = false) }
                    }
            }
        }

        /** Forget AI Scan Choice: withdraws "Continue", so the notice shows again before the next AI scan. */
        public fun forgetAiChoice() {
            receiptAi.forgetAiChoice()
            updateReceiptAi { it.copy(aiChoiceRemembered = receiptAi.isAiChoiceRemembered()) }
            // Reading recipes from pictures is agreed on the server too (V2). Best effort.
            val client = asks.current()?.takeIf { v2Switch.isOffered } ?: return
            viewModelScope.launch {
                withContext(NonCancellable) {
                    try {
                        client.recipeConsent(version = null)
                    } catch (_: AskFailure) {
                        // The notice shows again here either way.
                    }
                }
            }
        }

        private fun updateReceiptAi(change: (ReceiptAiRows) -> ReceiptAiRows) {
            mutableState.update { it.copy(receiptAi = change(it.receiptAi)) }
        }

        /** "Reset Learned Route?" ▸ Reset (iOS `AisleMemoryService.deleteLayout`): finished even if Settings closes. */
        public fun resetRoute(storeName: String) {
            viewModelScope.launch { withContext(NonCancellable) { aisleMemory.deleteLayout(storeName) } }
        }

        /**
         * "Clear Purchase History?" ▸ Clear (iOS `clearHistory`): every record goes, receipt lines' too, and the row says
         * "Cleared" (the screen plays the success haptic as it does).
         */
        public fun clearHistory() {
            viewModelScope.launch {
                withContext(NonCancellable) { history.clear() }
                updateData { it.copy(historyCleared = true) }
            }
        }

        /**
         * Export All Lists (Text) (iOS `exportText`, built only when tapped): every list this account sees, newest
         * updated first, as J2's [ListsTextExport] writes them, for the share sheet.
         */
        public fun exportLists() {
            viewModelScope.launch {
                val scope = account.account.value.lease.scope
                val visible = visibleLists(scope).first()
                if (visible.isEmpty()) return@launch
                val items = lists.visibleItems(scope).first()
                val text = ListsTextExport.text(visible.map { it to items[it.key].orEmpty() }, Locale.getDefault())
                updateData { it.copy(listsExport = text) }
            }
        }

        /** The share sheet has the text. */
        public fun listsExportShared(): Unit = updateData { it.copy(listsExport = null) }

        /**
         * Send Feedback's link, read when tapped (iOS `SuggestionTally.onDevice.feedbackMail`, ViewsSettingsView.swift:898-901): F8 §3
         * (docs/plans/designs/F8-suggestions-you-can-trust.md), this device's suggestion counts go under the email, where the person
         * sees them and can delete them; nothing is sent otherwise.
         */
        public fun feedbackMail(): String = SuggestionTallyStore.tally(settings).feedbackMail(FEEDBACK_MAIL)

        /** iOS `allLists`: every stored list [scope] sees (`isVisibleToCurrentAccount`), archived lists and templates too. */
        private fun visibleLists(scope: String): Flow<List<ClearList>> =
            combine(lists.activeLists(scope), lists.templates(scope), lists.archivedLists(scope)) { active, templates, archived ->
                active + templates + archived
            }

        private fun updateData(change: (DataRows) -> DataRows) {
            mutableState.update { it.copy(data = change(it.data)) }
        }

        /** iOS writes `@AppStorage` at once; a write that can't reach the disk leaves the old value, which the row shows again. */
        private fun <T> write(
            setting: AppSetting<T>,
            value: T,
        ) {
            viewModelScope.launch {
                withContext(NonCancellable) {
                    try {
                        settings.set(setting, value)
                    } catch (_: IOException) {
                        mutableState.update { it.withSettings() }
                    }
                }
            }
        }
    }

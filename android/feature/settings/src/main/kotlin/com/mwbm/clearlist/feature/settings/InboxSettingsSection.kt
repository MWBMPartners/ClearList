package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.ListAccessNotice
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy
import com.mwbm.clearlist.core.network.inbox.InboxDataModel
import com.mwbm.clearlist.core.network.inbox.InboxExportApi
import com.mwbm.clearlist.core.network.inbox.InboxExportFiles
import com.mwbm.clearlist.core.network.inbox.InboxNotifyApi
import com.mwbm.clearlist.core.network.inbox.InboxNotifyModel
import com.mwbm.clearlist.core.network.inbox.InboxNotifyPrefs
import com.mwbm.clearlist.core.network.inbox.InboxSettings
import com.mwbm.clearlist.core.network.inbox.InboxSettingsApi
import com.mwbm.clearlist.core.network.inbox.InboxSettingsModel
import com.mwbm.clearlist.feature.analytics.ExportFileProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

// Settings ▸ Smart Inbox (iOS `InboxSettingsSection`, ViewsInboxSettingsSection.swift; S1-12, S2-13, S2-14): the one-time AI and privacy
// consent, smart filing, the default lane, the opt-in for automatic filing (off until turned on), the daily digest with its time,
// urgent alerts, how long originals are kept, Capture Shortcuts, Delete, and Withdraw Consent. Saved on the server, so every
// device follows. Learned Rules and Capture Shortcuts are pages Settings pushes. Download My Data moved to Settings ▸ Account
// (AccountDownloadRows.kt; owner decision 12-18).

/** What Settings ▸ Smart Inbox shows. */
@Immutable
internal data class InboxSettingsState(
    val settings: InboxSettings = InboxSettings(),
    val loaded: Boolean = false,
    /** The settings and notification calls are in flight. */
    val saving: Boolean = false,
    val message: String? = null,
    val prefs: InboxNotifyPrefs = InboxNotifyPrefs(),
    val notifyLoaded: Boolean = false,
    val notifyMessage: String? = null,
    /** A delete is running. */
    val dataBusy: Boolean = false,
    val dataMessage: String? = null,
    val dataFailure: Boolean = false,
    /** ClearList V2 is on: the rows about choosing where things go. */
    val choices: Boolean = false,
    /** The level of each type (API_CONTRACT §15.5); empty where the server doesn't offer choosing. */
    val levels: List<InboxAutonomy> = emptyList(),
    val forgotten: Boolean = false,
    val levelsFailed: Boolean = false,
    /** "Let the AI See My Lists". */
    val about: ListAboutState = ListAboutState(),
)

/** What the section asks for. */
@Immutable
internal class InboxSettingsActions(
    val setSmartFiling: (Boolean) -> Unit = {},
    val turnOn: () -> Unit = {},
    val setLane: (String) -> Unit = {},
    val setAutoFile: (Boolean) -> Unit = {},
    val setDigest: (Boolean) -> Unit = {},
    val pickDigestTime: () -> Unit = {},
    val setUrgentAlerts: (Boolean) -> Unit = {},
    val setRetention: (Int) -> Unit = {},
    val deleteAll: () -> Unit = {},
    val withdrawConsent: () -> Unit = {},
    val openLevels: () -> Unit = {},
    val forgetLearned: () -> Unit = {},
    val setAbout: (Boolean) -> Unit = {},
    val readAgain: () -> Unit = {},
    val openPrivate: () -> Unit = {},
)

/** The section's view model over the three models (iOS `InboxSettingsModel`, `InboxNotifyModel`, `InboxDataModel`). */
@HiltViewModel
internal class InboxSettingsViewModel
    @Inject
    constructor(
        settingsApi: InboxSettingsApi,
        notifyApi: InboxNotifyApi,
        exportApi: InboxExportApi,
        private val store: InboxStore,
        private val appSettings: AppSettings,
        private val v2: V2Switch,
        private val reader: ListAboutReader,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val settings = InboxSettingsModel(settingsApi) { on -> InboxSmartFiling.setEnabled(appSettings, on) }
        private val notify = InboxNotifyModel(notifyApi)
        private val data =
            InboxDataModel(exportApi, null, File(context.cacheDir, ExportFileProvider.DIRECTORY), {
                reader.forget()
                store.forgetCurrentAccount()
            }) {
                store.stopCurrentUploads()
            }
        val about: StateFlow<ListAboutState> = reader.state
        private val mutable = MutableStateFlow(InboxSettingsState())
        val state: StateFlow<InboxSettingsState> = mutable.asStateFlow()
        private val gate = Mutex()
        private var working = false
        private var levels: List<InboxAutonomy> = emptyList()
        private var forgotten = false
        private var levelsFailed = false

        private fun publish() {
            mutable.value =
                InboxSettingsState(
                    settings = settings.settings,
                    loaded = settings.isLoaded,
                    saving = working,
                    message = settings.message,
                    prefs = notify.prefs,
                    notifyLoaded = notify.isLoaded,
                    notifyMessage = notify.message,
                    dataBusy = working || data.isBusy,
                    dataMessage = data.message,
                    dataFailure = data.isFailure,
                    choices = v2.isOn,
                    levels = levels,
                    forgotten = forgotten,
                    levelsFailed = levelsFailed,
                )
        }

        private fun op(block: suspend () -> Unit) {
            viewModelScope.launch {
                gate.withLock {
                    working = true
                    publish()
                    try {
                        block()
                    } finally {
                        working = false
                        publish()
                    }
                }
            }
        }

        /** The section appeared: the server's settings and notification preferences are read. */
        fun load() {
            if (v2.isOn) viewModelScope.launch { reader.load() }
            op {
                settings.load()
                publish()
                notify.load()
                // Asked only where the server offers choosing (`destinations`).
                levels = if (v2.isOn && store.state.value.canChoose) store.autonomy().orEmpty() else emptyList()
            }
        }

        /** After the notice: the agreement is recorded. No list is sent until [finishAboutReview]. */
        fun turnOnAbout() {
            reader.launch { turnOn() }
        }

        /** Done on the step after agreeing: the menu goes and the lists are read, however long this page stays open. */
        fun finishAboutReview() {
            reader.launch { finishReview() }
        }

        fun turnOffAbout() {
            reader.launch { turnOff() }
        }

        fun readAgain() {
            reader.launch { run(byHand = true) }
        }

        fun setPrivate(
            list: String,
            locked: Boolean,
        ) {
            reader.launch { setPrivate(list, locked) }
        }

        fun setLevel(
            type: String,
            level: String?,
        ) = op {
            val saved = store.setAutonomy(type, level)
            levelsFailed = saved == null
            if (saved != null) levels = saved
        }

        fun forgetLearned() =
            op {
                store.forgetLearning()
                forgotten = true
            }

        fun setSmartFiling(on: Boolean) = op { settings.setSmartFiling(on) }

        /** Consent (once), the switch, then the first read of the inbox and the capture key. */
        fun turnOn() =
            op {
                settings.agreeAndEnable()
                if (settings.settings.smartFiling) store.foreground(null)
            }

        fun setLane(lane: String) = op { settings.setDefaultLane(lane) }

        fun setAutoFile(on: Boolean) = op { settings.setAutoFile(on) }

        fun setRetention(days: Int) = op { settings.setRetention(days) }

        fun withdrawConsent() =
            op {
                settings.withdrawConsent()
                if (settings.message == null) store.forgetCalendarAdditions()
            }

        fun setDigest(on: Boolean) = op { notify.setDigest(on) }

        fun setUrgentAlerts(on: Boolean) = op { notify.setUrgentAlerts(on) }

        fun setDigestTime(
            hour: Int,
            minute: Int,
        ) = op { notify.setDigestTime(hour, minute) }

        fun deleteAll() = op { data.deleteAll() }

        override fun onCleared() {
            data.exportFinished()
        }
    }

/** Removes the folders an earlier export left in the cache (the app was closed with the share sheet open). Called at launch. */
public fun removeStaleInboxExports(context: Context) {
    InboxExportFiles.removeStale(File(context.cacheDir, ExportFileProvider.DIRECTORY))
}

/**
 * Settings ▸ Smart Inbox for a signed-in user, made over its own view model with its dialogs and the share sheet; null when [shown] is
 * false (signed out; iOS `if supabase.isAuthenticated { InboxSettingsSection() }`).
 */
@Composable
internal fun rememberInboxSettingsSection(
    shown: Boolean,
    onRules: () -> Unit,
    onShortcuts: () -> Unit,
): FormSection? {
    if (!shown) return null
    val viewModel = hiltViewModel<InboxSettingsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    var askConsent by rememberSaveable { mutableStateOf(false) }
    var confirmWithdraw by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    var showLevels by rememberSaveable { mutableStateOf(false) }
    val about by viewModel.about.collectAsStateWithLifecycle()
    var askAbout by rememberSaveable { mutableStateOf(false) }
    var showPrivate by rememberSaveable { mutableStateOf(false) }
    val actions =
        InboxSettingsActions(
            setSmartFiling = { on ->
                // iOS: off saves at once; on asks for consent first, once (ViewsInboxSettingsSection.swift `smartFiling`).
                if (!on) {
                    viewModel.setSmartFiling(false)
                } else if (state.settings.consentGiven) {
                    viewModel.turnOn()
                } else {
                    askConsent = true
                }
            },
            setLane = viewModel::setLane,
            setAutoFile = viewModel::setAutoFile,
            setDigest = viewModel::setDigest,
            pickDigestTime = { pickingTime = true },
            setUrgentAlerts = viewModel::setUrgentAlerts,
            setRetention = viewModel::setRetention,
            deleteAll = { confirmDelete = true },
            withdrawConsent = { confirmWithdraw = true },
            openLevels = { showLevels = true },
            forgetLearned = { confirmForget = true },
            setAbout = { on -> if (on) askAbout = true else viewModel.turnOffAbout() },
            readAgain = viewModel::readAgain,
            openPrivate = { showPrivate = true },
        )
    // The step after agreeing opens by itself, once each time Settings is shown, and stays as a row until Done.
    var reviewShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(about.isReviewDue) {
        if (about.isReviewDue && !reviewShown) {
            reviewShown = true
            showPrivate = true
        }
    }
    if (showPrivate && about.isOn) {
        PrivateListsSheet(
            about.lists,
            viewModel::setPrivate,
            onDismiss = { showPrivate = false },
            review = about.isReviewDue,
            onDone = {
                showPrivate = false
                if (about.isReviewDue) viewModel.finishAboutReview()
            },
        )
    }
    if (askAbout) {
        ListAccessNotice({ askAbout = false }) {
            askAbout = false
            // The Private Lists page follows, as soon as the switch is on.
            reviewShown = false
            viewModel.turnOnAbout()
        }
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text(stringResource(R.string.inbox_forget_title)) },
            text = { Text(stringResource(R.string.inbox_forget_message)) },
            confirmButton = {
                TextButton({
                    confirmForget = false
                    viewModel.forgetLearned()
                }) { Text(stringResource(R.string.inbox_forget), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmForget = false }) { Text(stringResource(R.string.inbox_settings_cancel)) } },
        )
    }
    if (showLevels) InboxLevelsSheet(state.levels, state.levelsFailed, viewModel::setLevel) { showLevels = false }
    if (askConsent) {
        AlertDialog(
            onDismissRequest = { askConsent = false },
            title = { Text(stringResource(R.string.inbox_settings_consent_title)) },
            text = { Text(stringResource(R.string.inbox_settings_consent_message)) },
            confirmButton = {
                TextButton({
                    askConsent = false
                    viewModel.turnOn()
                }) { Text(stringResource(R.string.inbox_settings_consent_agree)) }
            },
            dismissButton = { TextButton({ askConsent = false }) { Text(stringResource(R.string.inbox_settings_cancel)) } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.inbox_settings_delete_title)) },
            text = { Text(stringResource(R.string.inbox_settings_delete_message)) },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    viewModel.deleteAll()
                }) { Text(stringResource(R.string.inbox_settings_delete), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.inbox_settings_cancel)) } },
        )
    }
    if (confirmWithdraw) {
        AlertDialog(
            onDismissRequest = { confirmWithdraw = false },
            title = { Text(stringResource(R.string.inbox_settings_withdraw_title)) },
            text = { Text(stringResource(R.string.inbox_settings_withdraw_message)) },
            confirmButton = {
                TextButton({
                    confirmWithdraw = false
                    viewModel.withdrawConsent()
                }) { Text(stringResource(R.string.inbox_settings_withdraw), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ confirmWithdraw = false }) { Text(stringResource(R.string.inbox_settings_cancel)) } },
        )
    }
    if (pickingTime) {
        DigestTimeDialog(
            InboxNotifyPrefs.parseTime(state.prefs.digestTime) ?: (8 to 0),
            onDismiss = { pickingTime = false },
            onSave = { hour, minute ->
                pickingTime = false
                viewModel.setDigestTime(hour, minute)
            },
        )
    }
    return inboxSettingsSection(state.copy(about = about), actions, onRules, onShortcuts)
}

/** Android's time picker for the digest (iOS's compact date picker): the time in the account's zone, saved on Save. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DigestTimeDialog(
    initial: Pair<Int, Int>,
    onDismiss: () -> Unit,
    onSave: (hour: Int, minute: Int) -> Unit,
) {
    val picker = rememberTimePickerState(initial.first, initial.second, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.inbox_settings_digest_time_title)) },
        text = { Column { TimePicker(picker) } },
        confirmButton = {
            TextButton(
                { onSave(picker.hour, picker.minute) },
                Modifier.testTag("inbox-digest-time-save"),
            ) { Text(stringResource(R.string.inbox_settings_digest_time_save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.inbox_settings_cancel)) } },
    )
}

/** The section over [state]: iOS's rows in iOS's order, each with iOS's identifier. */
@Composable
internal fun inboxSettingsSection(
    state: InboxSettingsState,
    actions: InboxSettingsActions,
    onRules: () -> Unit,
    onShortcuts: () -> Unit,
): FormSection {
    val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
    val settings = state.settings
    val note: @Composable (String, String, Boolean) -> @Composable (RowPosition) -> Unit = { text, tag, warn ->
        { position ->
            FormRow(position) {
                BasicText(
                    text,
                    Modifier.testTag(tag),
                    style = textStyle(AppTextStyle.FOOTNOTE, if (warn) WarningText.color() else formSecondaryText()),
                )
            }
        }
    }
    if (!settings.ingestAvailable) rows += note(stringResource(R.string.inbox_settings_unavailable), "inbox-settings-note", false)
    val smartFilingTitle = stringResource(R.string.inbox_settings_smart_filing)
    rows +=
        { position ->
            FormToggleRow(
                position,
                smartFilingTitle,
                settings.smartFiling,
                actions.setSmartFiling,
                modifier = Modifier.testTag("inbox-smart-filing"),
                symbol = "tray",
                enabled = state.loaded && !state.saving && settings.ingestAvailable,
            )
        }
    if (settings.smartFiling) {
        val readingTitle = stringResource(R.string.inbox_settings_reading)
        rows +=
            { position ->
                MenuPickerRow(
                    position,
                    readingTitle,
                    "inbox-lane",
                    null,
                    listOf("instant", "overnight"),
                    settings.defaultLane,
                    { lane ->
                        stringResource(
                            if (lane ==
                                "instant"
                            ) {
                                R.string.inbox_settings_lane_instant
                            } else {
                                R.string.inbox_settings_lane_overnight
                            },
                        )
                    },
                    actions.setLane,
                    enabled = !state.saving,
                )
            }
        val autoTitle = stringResource(R.string.inbox_settings_auto_file)
        rows +=
            { position ->
                FormToggleRow(
                    position,
                    autoTitle,
                    settings.autoFile,
                    actions.setAutoFile,
                    modifier = Modifier.testTag("inbox-auto-file"),
                    enabled = !state.saving && settings.autoFileAvailable,
                )
            }
        val rulesTitle = stringResource(R.string.inbox_rules_title)
        rows +=
            { position ->
                ActionRow(position, rulesTitle, onRules, Modifier.tagged("inbox-rules-link"), symbol = "wand.and.stars", chevron = true)
            }
        if (state.choices) {
            if (state.levels.isNotEmpty()) {
                val levelsTitle = stringResource(R.string.inbox_levels_link)
                rows +=
                    { position ->
                        ActionRow(
                            position,
                            levelsTitle,
                            actions.openLevels,
                            Modifier.tagged("inbox-levels-link"),
                            symbol = "slider.horizontal.3",
                            chevron = true,
                        )
                    }
            }
            val forgetTitle = stringResource(if (state.forgotten) R.string.inbox_forgotten else R.string.inbox_forget_learned)
            rows +=
                { position ->
                    ActionRow(
                        position,
                        forgetTitle,
                        actions.forgetLearned,
                        Modifier.tagged("inbox-forget-learned"),
                        symbol = "arrow.counterclockwise",
                        enabled = !state.forgotten,
                    )
                }
        }
        val digestTitle = stringResource(R.string.inbox_settings_digest)
        rows +=
            { position ->
                FormToggleRow(
                    position,
                    digestTitle,
                    state.prefs.digest,
                    actions.setDigest,
                    modifier = Modifier.testTag("inbox-digest"),
                    enabled = state.notifyLoaded && !state.saving,
                )
            }
        if (state.prefs.digest) {
            val timeTitle = stringResource(R.string.inbox_settings_digest_time)
            val shown = digestTimeText(state.prefs.digestTime)
            rows +=
                { position ->
                    ActionRow(
                        position,
                        timeTitle,
                        actions.pickDigestTime,
                        Modifier.tagged("inbox-digest-time"),
                        value = shown,
                        enabled = !state.saving,
                    )
                }
        }
        val urgentTitle = stringResource(R.string.inbox_settings_urgent_alerts)
        rows +=
            { position ->
                FormToggleRow(
                    position,
                    urgentTitle,
                    state.prefs.urgentAlerts,
                    actions.setUrgentAlerts,
                    modifier = Modifier.testTag("inbox-urgent-alerts"),
                    enabled = state.notifyLoaded && !state.saving,
                )
            }
        state.notifyMessage?.let { rows += note(it, "inbox-notify-note", true) }
    }
    if (state.choices) rows += listAboutRows(state.about, settings.smartFiling, actions.setAbout, actions.readAgain, actions.openPrivate)
    if (state.loaded) {
        val keepTitle = stringResource(R.string.inbox_settings_keep_originals)
        rows +=
            { position ->
                MenuPickerRow(
                    position,
                    keepTitle,
                    "inbox-settings-retention",
                    null,
                    InboxSettings.RETENTION_CHOICES,
                    settings.retentionDays,
                    { days -> stringResource(retentionName(days)) },
                    actions.setRetention,
                    enabled = !state.saving,
                )
            }
        rows += note(stringResource(R.string.inbox_settings_retention_note), "inbox-settings-retention-note", false)
    }
    val helpTitle = stringResource(R.string.inbox_help_title)
    rows +=
        { position ->
            ActionRow(
                position,
                helpTitle,
                onShortcuts,
                Modifier.tagged("inbox-settings-shortcuts-link"),
                symbol = "bolt.fill",
                chevron = true,
            )
        }
    val deleteTitle = stringResource(R.string.inbox_settings_delete)
    rows +=
        { position ->
            ActionRow(
                position,
                deleteTitle,
                actions.deleteAll,
                Modifier.tagged("inbox-settings-delete"),
                symbol = "trash",
                enabled = !state.dataBusy,
            )
        }
    state.dataMessage?.let { rows += note(it, "inbox-settings-data-note", state.dataFailure) }
    if (settings.consentGiven) {
        val withdrawTitle = stringResource(R.string.inbox_settings_withdraw)
        rows += { position -> ActionRow(position, withdrawTitle, actions.withdrawConsent, Modifier.tagged("inbox-withdraw-consent")) }
    }
    state.message?.let { rows += note(it, "inbox-settings-note", true) }
    return FormSection(
        stringResource(R.string.inbox_settings_header),
        rows,
        footer = stringResource(if (settings.smartFiling) R.string.inbox_settings_footer_on else R.string.inbox_settings_footer_off),
    )
}

private fun retentionName(days: Int): Int =
    when (days) {
        0 -> R.string.inbox_settings_keep_none
        90 -> R.string.inbox_settings_keep_90
        else -> R.string.inbox_settings_keep_30
    }

/** "HH:MM" as the person's own time format ("08:00" or "8:00 am"). */
private fun digestTimeText(text: String): String {
    val (hour, minute) = InboxNotifyPrefs.parseTime(text) ?: (8 to 0)
    return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(LocalTime.of(hour, minute))
}

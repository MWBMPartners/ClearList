package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.FormValueRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog
import com.mwbm.clearlist.core.featureslogic.LearnedRoutes
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.network.ShareLinks
import com.mwbm.clearlist.core.platform.NotificationAccess

/** Account ▸ Delete Account (iOS `delete-account`, inventory §6). */
public const val DELETE_ACCOUNT_TAG: String = "delete-account"

/** About ▸ Privacy Policy (iOS `privacy-policy`, ViewsSettingsView.swift:971-975). */
public const val PRIVACY_POLICY_TAG: String = "privacy-policy"

/**
 * The form, in iOS's order (ViewsSettingsView.swift:120-136), Shared List Alerts only while signed in, and Sign Out and
 * Delete Account last in a section of their own. Account's recovery rows have nothing to recover on Android (PLAN §6.3).
 * Travel ▸ Scan Calendar Now is on only with Calendar Scanning on and the calendar readable ([calendarAccess]).
 * [onResetRoute], [onClearHistory], [onDeleteAccount] and [onBackUpUnassigned] ask before they act; [onResumeDeletion]
 * opens Delete Account.
 */
@Composable
internal fun settingsSections(
    state: SettingsState,
    actions: SettingsActions,
    version: String,
    notificationAccess: NotificationAccess,
    onCurrency: () -> Unit,
    onSignOut: () -> Unit,
    onResetRoute: (LearnedRoutes.Row) -> Unit = {},
    onClearHistory: () -> Unit = {},
    onCredits: () -> Unit = {},
    onLoyaltyCards: () -> Unit = {},
    onHousehold: () -> Unit = {},
    onStoreLocations: () -> Unit = {},
    onDeleteAccount: () -> Unit = {},
    onResumeDeletion: () -> Unit = {},
    onBackUpUnassigned: () -> Unit = {},
    onAiShortcuts: () -> Unit = {},
    calendarAccess: Boolean = false,
    leaveRemindersRefused: Boolean = false,
    /** Settings ▸ Payments (signed in only), right after Shared List Alerts (iOS `PaymentLinksSection`, ViewsSettingsView.swift:122). */
    payments: FormSection? = null,
    /** Settings ▸ Smart Inbox (signed in only), right after Payments (iOS `InboxSettingsSection`, ViewsSettingsView.swift:129). */
    inbox: FormSection? = null,
    /** Account ▸ Download My Data (signed in only), before Delete Account (iOS `AccountDownloadRows`, ViewsSettingsView.swift `accountActionsSection`). */
    download: AccountDownload = AccountDownload(),
    onOpenInsights: () -> Unit = {},
): List<FormSection> =
    listOfNotNull(
        accountSection(state.account, onBackUpUnassigned, actions),
        alertsSection(state.alerts, notificationAccess, actions).takeIf { state.alerts.isShown },
        payments,
        inbox,
        appearanceSection(state, actions, onCurrency),
        listsSection(state, actions),
        shoppingSection(state, actions),
        routesSection(state.data, onResetRoute),
        travelSection(state, actions, calendarAccess, leaveRemindersRefused),
        featuresSection(onOpenInsights.takeIf { state.v2.isOn }, onLoyaltyCards, onHousehold, onStoreLocations),
        receiptAiSection(state, actions),
        aiSection(state, actions, onAiShortcuts),
        dataSection(state.data, actions, onClearHistory),
        aboutSection(version, actions, onCredits),
        askSection(state.ask, actions).takeIf { state.v2.isOn && state.ask.isShown },
        // iOS has it above Appearance. Here it comes after About: debug builds only, and V1's Settings screens stay as they are.
        v2Section(state.v2, actions).takeIf { state.v2.isOffered },
        accountActionsSection(state.account, onSignOut, onDeleteAccount, onResumeDeletion, download),
    )

/** A switch row bound to [setting]. */
private fun switchRow(
    state: SettingsState,
    actions: SettingsActions,
    setting: AppSetting<Boolean>,
    title: @Composable () -> String,
    symbol: String? = null,
): @Composable (RowPosition) -> Unit =
    { position ->
        FormToggleRow(position, title(), state.isOn(setting), { actions.setSwitch(setting, it) }, symbol = symbol)
    }

// Account (ViewsSettingsView.swift:273-348)

/**
 * Signed in (:275-321): the account, its display name and any error (in the warning colour), and Back Up Unassigned
 * Personal Lists (always: it adopts whatever no account backs up). Sign Out and Delete Account are last in Settings
 * ([accountActionsSection]). iOS's three recovery rows (:304-318) read data Android never has.
 */
@Composable
private fun accountSection(
    rows: AccountRows,
    onBackUpUnassigned: () -> Unit,
    actions: SettingsActions,
): FormSection {
    val header = stringResource(R.string.settings_account)
    if (!rows.isSignedIn) {
        return FormSection(
            header,
            listOf(
                { position ->
                    FormRow(position) {
                        BasicText(stringResource(R.string.settings_sign_in_prompt), style = appText(14f, formSecondaryText()))
                    }
                },
                { position ->
                    ActionRow(
                        position,
                        stringResource(R.string.settings_sign_in),
                        actions.signIn,
                        symbol = "person.crop.circle",
                        titleStyle = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold),
                    )
                },
            ),
        )
    }
    val signedIn: @Composable (RowPosition) -> Unit = { position ->
        val tokens = ClearlistTheme.tokens
        FormRow(
            position,
            Modifier.semantics(mergeDescendants = true) {},
            separatorStart = FormMetrics.CardPadding + FormMetrics.LabelIconWidth,
        ) {
            Box(Modifier.width(FormMetrics.LabelIconWidth), contentAlignment = Alignment.CenterStart) {
                Symbol("person.crop.circle.badge.checkmark", 15f, tokens.colors.text)
            }
            BasicText(stringResource(R.string.settings_signed_in), Modifier.weight(1f), style = appText(15f, tokens.colors.text))
            Symbol("checkmark.icloud.fill", 15f, tokens.system.green)
        }
    }
    val name: @Composable (RowPosition) -> Unit = { position -> DisplayNameRow(position, rows, actions) }
    val error: (@Composable (RowPosition) -> Unit)? =
        rows.error?.let { message ->
            { position ->
                FormRow(position, vertical = 12.dp) {
                    BasicText(message, style = appText(13f, WarningText.color()))
                }
            }
        }
    val backUp: @Composable (RowPosition) -> Unit = { position ->
        ActionRow(position, stringResource(R.string.settings_backup), onBackUpUnassigned)
    }
    return FormSection(
        header,
        listOfNotNull(signedIn, name, error, backUp),
        footer = stringResource(R.string.settings_account_footer),
    )
}

/**
 * Signed in, last in Settings with no header (ViewsSettingsView.swift:350-366): Sign Out (off while a deletion is pending),
 * Resume Account Deletion and its note while one is, Download My Data (with its note), and Delete Account. iOS's `styledRow` draws every button in the
 * style's text colour, Sign Out and Delete Account too (settings-account-*). Signed out, none.
 */
@Composable
internal fun accountActionsSection(
    rows: AccountRows,
    onSignOut: () -> Unit,
    onDeleteAccount: () -> Unit,
    onResumeDeletion: () -> Unit,
    download: AccountDownload,
): FormSection? {
    if (!rows.isSignedIn) return null
    val signOut: @Composable (RowPosition) -> Unit = { position ->
        ActionRow(position, stringResource(R.string.settings_sign_out), onSignOut, enabled = !rows.signOutBlocked)
    }
    val resume: (@Composable (RowPosition) -> Unit)? =
        if (rows.deletionPending) {
            { position -> ActionRow(position, stringResource(R.string.settings_resume_deletion), onResumeDeletion) }
        } else {
            null
        }
    val resumeNote: (@Composable (RowPosition) -> Unit)? =
        if (rows.deletionPending) {
            { position ->
                FormRow(position, vertical = 12.dp) {
                    BasicText(
                        stringResource(R.string.settings_resume_deletion_note),
                        style = textStyle(AppTextStyle.CALLOUT, formSecondaryText()),
                    )
                }
            }
        } else {
            null
        }
    val downloadTitle = stringResource(R.string.settings_download_my_data)
    val downloadRow: @Composable (RowPosition) -> Unit = { position ->
        ActionRow(
            position,
            downloadTitle,
            download.export,
            Modifier.tagged(ACCOUNT_DOWNLOAD_TAG),
            symbol = "square.and.arrow.up",
            enabled = !download.busy,
        )
    }
    val downloadNote: (@Composable (RowPosition) -> Unit)? =
        download.message?.let { text ->
            { position ->
                FormRow(position) {
                    BasicText(
                        text,
                        Modifier.testTag(ACCOUNT_DOWNLOAD_NOTE_TAG),
                        style = textStyle(AppTextStyle.FOOTNOTE, if (download.failure) WarningText.color() else formSecondaryText()),
                    )
                }
            }
        }
    val delete: @Composable (RowPosition) -> Unit = { position ->
        ActionRow(position, stringResource(R.string.settings_delete_account_action), onDeleteAccount, Modifier.tagged(DELETE_ACCOUNT_TAG))
    }
    return FormSection(null, listOfNotNull(signOut, resume, resumeNote, downloadRow, downloadNote, delete))
}

/**
 * The display name others see (:273-302): the field (words capitalised, capped at 60 as it's typed), then Save (14
 * semibold), a spinner while saving, or the green tick once saved. Save is off for a blank name or the one already saved.
 */
@Composable
private fun DisplayNameRow(
    position: RowPosition,
    rows: AccountRows,
    actions: SettingsActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val placeholder = stringResource(R.string.settings_display_name)
    FormRow(position) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (rows.nameDraft.isEmpty()) BasicText(placeholder, style = formBody(tokens.system.placeholder))
            BasicTextField(
                rows.nameDraft,
                actions.editName,
                Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
                textStyle = formBody(colors.text),
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                // Done saves the name and closes the keyboard, as iOS's Return does.
                keyboardActions =
                    KeyboardActions(onDone = {
                        actions.saveName()
                        defaultKeyboardAction(ImeAction.Done)
                    }),
            )
        }
        Spacer(Modifier.width(10.dp))
        when {
            rows.isSavingName -> CircularProgressIndicator(Modifier.size(20.dp), color = formSecondaryText(), strokeWidth = 2.dp)
            rows.nameSaved ->
                Symbol("checkmark.circle.fill", 17f, tokens.system.green, contentDescription = stringResource(R.string.settings_name_saved))
            else ->
                BasicText(
                    stringResource(R.string.settings_save),
                    Modifier.clickable(enabled = rows.canSaveName, role = Role.Button, onClick = actions.saveName),
                    // In the style's text colour, as `styledRow` draws every button (settings-account-*'s Save).
                    style = appText(14f, if (rows.canSaveName) colors.text else formSecondaryText(), FontWeight.SemiBold),
                )
        }
    }
}

// Shared List Alerts (ViewsComponentsListAlertsSection.swift)

/**
 * Which batched alerts this account gets (iOS `ListAlertsSection`): "Turn On Notifications" while Android hasn't asked
 * yet, or "Turn On Notifications in Settings" once they're refused or off; the two switches, off until the account's
 * choices are read; and in the warning colour why they couldn't be read or saved.
 */
@Composable
private fun alertsSection(
    rows: AlertRows,
    access: NotificationAccess,
    actions: SettingsActions,
): FormSection {
    val turnOn =
        when (access) {
            NotificationAccess.ALLOWED -> null
            NotificationAccess.NOT_ASKED -> stringResource(R.string.settings_alerts_turn_on)
            NotificationAccess.REFUSED -> stringResource(R.string.settings_alerts_turn_on_in_settings)
        }
    val given = stringResource(R.string.settings_alerts_given)
    val collected = stringResource(R.string.settings_alerts_collected)
    val failure =
        when {
            rows.loadFailed -> stringResource(R.string.settings_alerts_unavailable)
            rows.saveFailed -> stringResource(R.string.settings_alerts_save_failed)
            else -> null
        }
    return FormSection(
        stringResource(R.string.settings_alerts),
        listOfNotNull(
            turnOn?.let { title ->
                { position: RowPosition -> ActionRow(position, title, actions.turnOnNotifications, symbol = "bell.slash") }
            },
            { position: RowPosition ->
                FormToggleRow(position, given, rows.prefs.itemsGiven, actions.setItemsGiven, enabled = rows.loaded)
            },
            { position: RowPosition ->
                FormToggleRow(position, collected, rows.prefs.itemsCollected, actions.setItemsCollected, enabled = rows.loaded)
            },
            failure?.let { message ->
                { position: RowPosition ->
                    FormRow(position, vertical = 12.dp) {
                        BasicText(message, style = textStyle(AppTextStyle.CAPTION, WarningText.color()))
                    }
                }
            },
        ),
        footer = stringResource(R.string.settings_alerts_footer),
    )
}

// Appearance (:373-417)

@Composable
private fun appearanceSection(
    state: SettingsState,
    actions: SettingsActions,
    onCurrency: () -> Unit,
): FormSection =
    FormSection(
        stringResource(R.string.settings_appearance),
        listOf(
            { position ->
                val colors = ClearlistTheme.colors
                FormRow(position, vertical = STYLE_ROW_PADDING) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        BasicText(stringResource(R.string.settings_style), style = formBody(colors.text))
                        StylePicker(state.style, actions.setStyle)
                        val design = ClearlistStyle.fromRaw(state.style.raw)
                        BasicText(stringResource(design.summary), style = footnote(formSecondaryText()))
                    }
                }
            },
            { position ->
                FormRow(position, vertical = SEGMENT_ROW_PADDING) { LightDarkPicker(state.colorScheme, actions.setColorScheme) }
            },
            { position ->
                FormRow(position, vertical = STACK_ROW_PADDING) { AccentSwatches(state.defaultAccentHex, actions.setDefaultAccent) }
            },
            { position ->
                ActionRow(
                    position,
                    stringResource(R.string.settings_currency),
                    onCurrency,
                    value = CurrencyCatalog.summary(state.currencyCode, LocalLocale.current.platformLocale),
                    chevron = true,
                )
            },
        ),
    )

// Shopping (:452-461)

@Composable
private fun shoppingSection(
    state: SettingsState,
    actions: SettingsActions,
): FormSection =
    FormSection(
        stringResource(R.string.settings_shopping),
        listOf(
            switchRow(state, actions, AppSetting.SHAKE_ENABLED, { stringResource(R.string.settings_shake) }),
            switchRow(state, actions, AppSetting.KEEP_SCREEN_ON, { stringResource(R.string.settings_keep_screen_on) }),
        ),
        footer = stringResource(R.string.settings_shopping_footer),
    )

// Ask ClearList (ViewsHomeAsk.swift:266-284): withdrawing the agreement.

@Composable
private fun askSection(
    rows: AskRows,
    actions: SettingsActions,
): FormSection {
    val title = stringResource(R.string.ask_settings_withdraw)
    val red = ClearlistTheme.tokens.system.red
    val footer =
        when (rows.message) {
            AskRows.Message.WITHDRAWN -> R.string.ask_settings_withdrawn
            AskRows.Message.FAILED -> R.string.ask_settings_failed
            null -> R.string.ask_settings_agreed
        }
    val withdraw: (@Composable (RowPosition) -> Unit)? =
        if (rows.agreed) {
            { position ->
                ActionRow(
                    position,
                    title,
                    actions.withdrawAsk,
                    Modifier.testTag("ask-withdraw"),
                    enabled = !rows.isWithdrawing,
                    titleStyle = formBody(red),
                )
            }
        } else {
            null
        }
    return FormSection(stringResource(R.string.ask_settings_title), listOfNotNull(withdraw), footer = stringResource(footer))
}

// ClearList V2 (ViewsSettingsView.swift:426-444): the switch, and the start screen while it is on.
@Composable
private fun v2Section(
    v2: V2Rows,
    actions: SettingsActions,
): FormSection {
    val start: (@Composable (RowPosition) -> Unit)? =
        if (v2.isOn) {
            { position ->
                MenuPickerRow(
                    position,
                    stringResource(R.string.settings_v2_start),
                    "v2-start",
                    null,
                    StartScreen.entries,
                    v2.start,
                    { stringResource(if (it == StartScreen.HOME) R.string.settings_v2_start_home else R.string.settings_v2_start_lists) },
                    actions.setStartScreen,
                )
            }
        } else {
            null
        }
    return FormSection(
        stringResource(R.string.settings_v2_header),
        listOfNotNull(
            { position: RowPosition ->
                FormToggleRow(
                    position,
                    stringResource(R.string.settings_v2_shell),
                    v2.isOn,
                    actions.setV2Shell,
                    Modifier.testTag("v2-shell"),
                )
            },
            start,
        ),
        footer = stringResource(R.string.settings_v2_footer),
    )
}

// Features (:540-571): Loyalty Cards, Household and Store Locations push their pages.

@Composable
private fun featuresSection(
    onOpenInsights: (() -> Unit)?,
    onLoyaltyCards: () -> Unit,
    onHousehold: () -> Unit,
    onStoreLocations: () -> Unit,
): FormSection =
    FormSection(
        stringResource(R.string.settings_features),
        listOfNotNull(
            onOpenInsights?.let { open ->
                { position: RowPosition ->
                    // Analytics, once its tab has gone (ViewsSettingsView.swift:633-640).
                    ActionRow(
                        position,
                        stringResource(R.string.settings_insights),
                        open,
                        symbol = "chart.bar.fill",
                        chevron = true,
                        modifier = Modifier.testTag("settings-insights"),
                    )
                }
            },
            { position ->
                ActionRow(position, stringResource(R.string.loyalty_title), onLoyaltyCards, symbol = "creditcard.fill", chevron = true)
            },
            { position ->
                ActionRow(position, stringResource(R.string.household_title), onHousehold, symbol = "person.2.fill", chevron = true)
            },
            { position ->
                // iOS's Find Receipts in Photos follows; it is iPhone-only by owner decision (PLAN §6.3).
                ActionRow(position, stringResource(R.string.stores_title), onStoreLocations, symbol = "mappin.circle.fill", chevron = true)
            },
        ),
    )

// AI & Automation (:664-692): the switches, then AI Shortcuts Pack pushed.

@Composable
private fun aiSection(
    state: SettingsState,
    actions: SettingsActions,
    onAiShortcuts: () -> Unit,
): FormSection {
    val master = switchRow(state, actions, AiSettings.MASTER, { stringResource(R.string.settings_ai_enable) }, symbol = "wand.and.stars")
    val permissions =
        if (!state.showsAiPermissions) {
            emptyList()
        } else {
            listOf(
                switchRow(state, actions, AppSetting.AI_ADDING_ITEMS, { stringResource(R.string.settings_ai_adding_items) }),
                switchRow(state, actions, AppSetting.AI_READING_LISTS, { stringResource(R.string.settings_ai_reading_lists) }),
                switchRow(state, actions, AppSetting.AI_READING_SPENDING, { stringResource(R.string.settings_ai_reading_spending) }),
                switchRow(state, actions, AppSetting.AI_CREATING_LISTS, { stringResource(R.string.settings_ai_creating_lists) }),
                switchRow(state, actions, AppSetting.AI_CHECKING_OFF, { stringResource(R.string.settings_ai_checking_off) }),
                { position ->
                    ActionRow(
                        position,
                        stringResource(R.string.settings_ai_shortcuts),
                        onAiShortcuts,
                        symbol = "sparkles.rectangle.stack",
                        chevron = true,
                    )
                },
            )
        }
    return FormSection(
        stringResource(R.string.settings_ai),
        listOf(master) + permissions,
        footer = stringResource(if (state.showsAiPermissions) R.string.settings_ai_footer_on else R.string.settings_ai_footer_off),
    )
}

// Travel (ViewsSettingsView.swift:722-772)

/**
 * Calendar Scanning, Scan Calendar Now and Temperature, then the trip settings iOS keeps here too: Shift Later Plans,
 * Default Travel Mode and Leave Reminders, with its footnote while it is on and notifications are refused. The footer is
 * iOS's two: what Calendar Scanning does, then the trip settings'.
 */
@Composable
private fun travelSection(
    state: SettingsState,
    actions: SettingsActions,
    calendarAccess: Boolean,
    leaveRemindersRefused: Boolean,
): FormSection =
    FormSection(
        stringResource(R.string.settings_travel),
        listOf(
            switchRow(
                state,
                actions,
                AppSetting.TRAVEL_DETECTION_ENABLED,
                { stringResource(R.string.settings_calendar_scanning) },
                symbol = "calendar.badge.clock",
            ),
        ) +
            // iOS shows the footnote and its Open Settings under the toggle while scanning is on but the calendar is refused.
            (
                if (state.isOn(AppSetting.TRAVEL_DETECTION_ENABLED) && !calendarAccess) {
                    listOf<@Composable (RowPosition) -> Unit>({ position -> CalendarRefusedRow(position, actions.openAppSettings) })
                } else {
                    emptyList()
                }
            ) +
            listOf<@Composable (RowPosition) -> Unit>(
                { position ->
                    // iOS `.disabled(!travelDetectionEnabled || !travelService.hasCalendarAccess())`.
                    ActionRow(
                        position,
                        stringResource(R.string.settings_scan_calendar_now),
                        actions.scanCalendar,
                        symbol = "magnifyingglass",
                        enabled = state.isOn(AppSetting.TRAVEL_DETECTION_ENABLED) && calendarAccess,
                    )
                },
                { position -> TemperatureUnitPicker(position, state.temperatureUnit, actions.setTemperatureUnit) },
                // iOS `Toggle("Shift Later Plans")`, accessibilityIdentifier "settings-shift-later".
                { position ->
                    FormToggleRow(
                        position,
                        stringResource(R.string.settings_shift_later),
                        state.isOn(AppSetting.SHIFT_LATER_PLANS),
                        { actions.setSwitch(AppSetting.SHIFT_LATER_PLANS, it) },
                        modifier = Modifier.testTag("settings-shift-later"),
                    )
                },
                // iOS `Picker("Default Travel Mode")`, identifier "settings-travel-mode".
                { position -> TravelModePicker(position, state.defaultTravelMode, actions.setDefaultTravelMode) },
                // iOS `Toggle("Leave Reminders")`, identifier "settings-leave-reminders".
                { position ->
                    FormToggleRow(
                        position,
                        stringResource(R.string.settings_leave_reminders),
                        state.isOn(AppSetting.LEAVE_REMINDERS),
                        { actions.setSwitch(AppSetting.LEAVE_REMINDERS, it) },
                        modifier = Modifier.testTag("settings-leave-reminders"),
                    )
                },
            ) +
            // iOS shows the footnote under the toggle only while it is on and notifications are refused.
            if (state.isOn(AppSetting.LEAVE_REMINDERS) && leaveRemindersRefused) {
                listOf<@Composable (RowPosition) -> Unit>(
                    { position ->
                        FormRow(position) {
                            BasicText(
                                stringResource(R.string.settings_leave_reminders_off),
                                Modifier.testTag("settings-leave-reminders-off"),
                                style = footnote(formSecondaryText()),
                            )
                        }
                    },
                )
            } else {
                emptyList()
            },
        footer = stringResource(R.string.settings_travel_footer) + "\n\n" + stringResource(R.string.settings_trip_footer),
    )

/**
 * "Turn on Calendars for ClearList in Settings to scan." in the warning colour, with "Open Settings" under it
 * (iOS `settings-calendar-off` and `settings-calendar-open-settings`, ViewsSettingsView.swift:788-799).
 */
@Composable
private fun CalendarRefusedRow(
    position: RowPosition,
    openSettings: () -> Unit,
) {
    FormRow(position) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                stringResource(R.string.settings_calendar_off),
                Modifier.testTag("settings-calendar-off"),
                style = footnote(WarningText.color()),
            )
            BasicText(
                stringResource(R.string.settings_calendar_open_settings),
                Modifier
                    .testTag("settings-calendar-open-settings")
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = openSettings)
                    .wrapContentHeight(Alignment.CenterVertically),
                style = footnote(ClearlistTheme.colors.accent).copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

// Lists (ViewsSettingsView.swift:776-793)

@Composable
private fun listsSection(
    state: SettingsState,
    actions: SettingsActions,
): FormSection =
    FormSection(
        stringResource(R.string.settings_lists),
        listOf(
            { position -> ListTypePicker(position, state.defaultListType, actions.setDefaultListType) },
            switchRow(state, actions, AppSetting.SMART_SUGGESTIONS, { stringResource(R.string.settings_smart_suggestions) }),
            { position -> CrossOutGesturePicker(position, state.crossOutGesture, actions.setCrossOutGesture) },
        ),
        footer = stringResource(R.string.settings_lists_footer),
    )

// About (:935-973), Privacy Policy before Credits.

/**
 * iOS's rows, Privacy Policy among them (M14d, ViewsSettingsView.swift:971-975): Play's User Data policy and App
 * Review want a link to the privacy policy inside the app, so the website's /privacy opens in the browser, with
 * Apple's privacy glyph (`hand.raised`).
 */
@Composable
private fun aboutSection(
    version: String,
    actions: SettingsActions,
    onCredits: () -> Unit,
): FormSection =
    FormSection(
        stringResource(R.string.settings_about),
        listOf(
            { position -> FormValueRow(position, stringResource(R.string.settings_version), version) },
            { position ->
                ActionRow(position, stringResource(R.string.settings_share_app), actions.shareApp, symbol = "square.and.arrow.up")
            },
            { position -> ActionRow(position, stringResource(R.string.settings_send_feedback), actions.sendFeedback, symbol = "envelope") },
            { position ->
                ActionRow(
                    position,
                    stringResource(R.string.settings_privacy_policy),
                    { actions.openLink(ShareLinks.PRIVACY) },
                    Modifier.tagged(PRIVACY_POLICY_TAG),
                    symbol = "hand.raised",
                )
            },
            // iOS `NavigationLink("Credits")`: no icon, the push's chevron.
            { position -> ActionRow(position, stringResource(R.string.credits_title), onCredits, chevron = true) },
        ),
    )

/** iOS `.app(.footnote)`: 13, Compact's 12. */
@Composable
@ReadOnlyComposable
private fun footnote(color: Color): TextStyle = textStyle(AppTextStyle.FOOTNOTE, color)

private val STYLE_ROW_PADDING = 18.5.dp
private val STACK_ROW_PADDING = 15.dp
private val SEGMENT_ROW_PADDING = 14.dp

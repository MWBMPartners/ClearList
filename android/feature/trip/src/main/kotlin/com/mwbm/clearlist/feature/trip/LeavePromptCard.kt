package com.mwbm.clearlist.feature.trip

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.featureslogic.LeavePrompt
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.platform.NotificationAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

// The card on today's Day page that asks for notification permission (iOS ViewsLeavePromptCard.swift; holiday plan M9a §2.6):
// "Know when to leave". Never shown unprompted anywhere else. The rule is the pure `LeavePrompt.shows`; the card adds the system's
// answer (not asked yet: Android 13 and later) and the person's "Not Now". iOS's `-clearlist.uiTestLeavePrompt show` has no Android
// counterpart: the Compose tests hand the card its state.
//
// Identifiers: leave-prompt, leave-prompt-on, leave-prompt-dismiss.

/**
 * The card (iOS `LeavePromptCard.card`, :23-49): the bell, "Know when to leave" over its message, then "Turn On" and "Not Now", which
 * stack when they don't fit side by side (`ViewThatFits`). Both buttons are at least 48 dp tall.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LeavePromptCard(
    onTurnOn: () -> Unit,
    onNotNow: () -> Unit,
    modifier: Modifier = Modifier,
    asking: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.leave_prompt_title)
    val message = stringResource(R.string.leave_prompt_message)
    Column(
        modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(colors.accent.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(12.dp)
            .semantics { testTag = "leave-prompt" },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // iOS combines the symbol and its two lines into one element.
        Row(
            Modifier.semantics(mergeDescendants = true) { contentDescription = "$title. $message" },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SymbolIcon("bell.badge", null, colors.accent, Modifier.clearAndSetSemantics {})
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(title, style = appText(17f, colors.text, FontWeight.SemiBold))
                BasicText(message, style = appText(15f, colors.textSecondary))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardButton(stringResource(R.string.leave_prompt_on), "leave-prompt-on", prominent = true, enabled = !asking, onClick = onTurnOn)
            CardButton(
                stringResource(R.string.leave_prompt_not_now),
                "leave-prompt-dismiss",
                prominent = false,
                enabled = true,
                onClick = onNotNow,
            )
        }
    }
}

/** iOS `.borderedProminent` ("Turn On": the accent, white text) and `.bordered` ("Not Now": the accent at 12%, accent text). */
@Composable
private fun CardButton(
    text: String,
    tag: String,
    prominent: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(
                // The style's filled accent and its ink: white on a dark-mode accent was 1.1–2.9:1 (iOS `LeavePromptCard`, :59-61).
                if (prominent) colors.accentFill else colors.accent.copy(alpha = 0.12f),
                RoundedCornerShape(8.dp),
            ).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp)
            .semantics { testTag = tag },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text,
            style =
                if (prominent) {
                    appText(15f, colors.onAccentFill, FontWeight.SemiBold)
                } else {
                    appText(15f, colors.accent)
                },
        )
    }
}

/** What the card's rule reads of a day's plans. */
internal object LeavePromptRule {
    /** A timed plan that hasn't started, isn't done and isn't crossed out (iOS `LeavePromptCard.hasUpcomingTimedPlan`, :87-93). */
    fun hasUpcomingTimedPlan(
        plans: List<ListItem>,
        now: Instant,
    ): Boolean =
        plans.any { item ->
            val start = item.startAt ?: return@any false
            start > now && !item.isChecked && !item.isCrossedOut
        }
}

/**
 * Whether the card is up: reads the setting, the dismissal and notification permission (never asked: [ClearlistNotifications.access] is
 * [NotificationAccess.NOT_ASKED], so never before Android 13), then applies [LeavePrompt.shows]. Held apart from the card so it is
 * testable without Hilt.
 */
@HiltViewModel
internal class LeavePromptViewModel
    @Inject
    constructor(
        private val settings: AppSettings,
        private val prompt: NotificationPrompt,
        private val nowNext: NowNextNotices,
    ) : ViewModel() {
        val enabled: StateFlow<Boolean> =
            settings.flow(AppSetting.LEAVE_REMINDERS).stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.LEAVE_REMINDERS])
        val dismissed: StateFlow<Boolean> =
            settings
                .flow(AppSetting.LEAVE_PROMPT_DISMISSED)
                .stateIn(viewModelScope, SharingStarted.Eagerly, settings[AppSetting.LEAVE_PROMPT_DISMISSED])

        /** Notifications were never asked for (and can be, on Android 13 and later). */
        fun notAskedYet(context: Context): Boolean =
            ClearlistNotifications.access(context, prompt.hasAsked, ClearlistNotifications.TRIP_LEAVE) == NotificationAccess.NOT_ASKED

        /** "Not Now": the card stays away on this device. */
        fun dismiss() {
            viewModelScope.launch { settings.set(AppSetting.LEAVE_PROMPT_DISMISSED, true) }
        }

        /** "Turn On" is about to show the system's question (the app asks once). */
        fun asking() = prompt.asking()

        /** The system answered: registered for alerts when allowed, and Now and next looks again. */
        fun answered(allowed: Boolean) {
            prompt.answered(allowed)
            viewModelScope.launch { nowNext.refresh() }
        }
    }

/**
 * The card on today's page, if it should be there (iOS `DayPage`'s first row, ViewsTripDayView.swift:223-229): [hasUpcomingTimedPlan]
 * for the page it sits on, which is today's and the one on screen.
 */
@Composable
internal fun LeavePromptHost(
    hasUpcomingTimedPlan: Boolean,
    model: LeavePromptViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val enabled by model.enabled.collectAsStateWithLifecycle()
    val dismissed by model.dismissed.collectAsStateWithLifecycle()
    var notAsked by remember { mutableStateOf(model.notAskedYet(context)) }
    // Read again as the screen comes back (Android's settings may have changed it).
    LifecycleResumeEffect(Unit) {
        notAsked = model.notAskedYet(context)
        onPauseOrDispose {}
    }
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            model.answered(allowed)
            notAsked = model.notAskedYet(context)
        }
    if (LeavePrompt.shows(enabled, notAsked, dismissed, isToday = true, hasUpcomingTimedPlan = hasUpcomingTimedPlan)) {
        LeavePromptCard(
            onTurnOn = {
                model.asking()
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            },
            onNotNow = model::dismiss,
        )
    }
}

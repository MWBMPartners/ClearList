package com.mwbm.clearlist.feature.itemdetail

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.data.DateReminderStore
import com.mwbm.clearlist.core.data.ItemDateReminders
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.data.reminderId
import com.mwbm.clearlist.core.designsystem.component.ItemReminderSheet
import com.mwbm.clearlist.core.designsystem.component.ReminderNote
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemReminder
import com.mwbm.clearlist.core.featureslogic.ReminderHold
import com.mwbm.clearlist.core.featureslogic.ReminderOverride
import com.mwbm.clearlist.core.featureslogic.ReminderPlan
import com.mwbm.clearlist.core.featureslogic.SnoozeChoice
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** What has passed, and the item's reminder. Nothing for an item with no date that can remind. */
@Composable
internal fun ItemReminderRows(
    whenWhere: WhenWhere,
    item: ListItem,
    facts: ItemFacts,
    list: ClearList?,
    rows: List<Pair<ListItem, ClearList>>,
    accent: Color,
) {
    // A row that only shows another item has no reminder of its own: that item's page has it.
    if (item.sameItemId != null && rows.any { it.first.id == item.sameItemId }) return
    // A booking's cancel-by date is reminded of even with no date in the details.
    if (item.cancelByText == null && facts.dates.none { it.role in ItemDates.ROLES && it.basis?.isFirm == true }) return
    val context = LocalContext.current
    val store = whenWhere.reminders
    // The choices are kept outside what Compose watches.
    var revision by remember { mutableIntStateOf(0) }
    var editing by rememberSaveable(item.id) { mutableStateOf(false) }
    var notificationsOff by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationsOff = !granted
            whenWhere.reschedule()
        }

    fun changed(wantsNotices: Boolean) {
        revision++
        if (wantsNotices && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            notificationsOff = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        whenWhere.reschedule()
    }

    val now = Instant.now().epochSecond
    val zone = ZoneId.systemDefault()
    val state = ItemDates.state(facts, now, zone).state
    if (state != "open") ReminderNote(stringResource(if (state == "expired") R.string.reminder_expired else R.string.reminder_passed))
    if (list == null || item.isChecked || item.isCrossedOut) return
    val settings = remember(revision, list.id) { store.settings(list.treeRootId) }
    val thing = item.reminderId
    val own = remember(revision, thing) { store.override(thing) }
    val on = own?.on ?: settings.on
    val trial = (own ?: ReminderOverride()).copy(on = true)
    val would = ItemDates.reminders(thing.toString(), facts, settings, since = now, now = now, zone = zone, override = trial).firstOrNull()
    val reminders = remember(whenWhere) { ItemDateReminders(whenWhere.prefs) { _, _ -> "" } }
    val me = whenWhere.myUserId()
    val moment = Instant.ofEpochSecond(now)
    val pending = reminders.pending(thing, rows, me, moment, zone)
    // Whatever will really come next: these dates', the due one or the cancel-by one.
    val next =
        ReminderPlan.next(
            pending?.reminders?.map { it.at }.orEmpty(),
            reminders.others(item, list, me, moment),
            now,
        )
    Column(Modifier.fillMaxWidth()) {
        if (next != null) {
            val said =
                DateTimeFormatter
                    .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                    .format(Instant.ofEpochSecond(next).atZone(zone))
            ReminderNote(stringResource(R.string.reminder_next, said))
        } else if (on) {
            ReminderNote(stringResource(R.string.reminder_none))
        }
        if (on) {
            ReminderAction(R.string.reminder_change, "bell.badge", "reminder-change", accent) { editing = true }
            if (pending != null) {
                ReminderAnswers(reminders, store, thing, pending, me, now, zone, accent) { reminder, choice ->
                    reminders.answer(thing, reminder, choice, rows, me, Instant.now(), zone)
                    changed(wantsNotices = false)
                }
                if (!store.hold(thing, pending.since.mark).isEmpty) {
                    ReminderAction(R.string.reminder_restore, "arrow.uturn.backward", "reminder-restore", accent) {
                        store.set(ReminderHold(), thing)
                        changed(wantsNotices = false)
                    }
                }
            }
        } else if (would != null) {
            val days = own?.daysBefore ?: settings.daysBefore
            val offer =
                when (val day = days.singleOrNull()) {
                    null -> stringResource(R.string.reminder_offer_several)
                    0 -> stringResource(R.string.reminder_offer_on_day)
                    1 -> stringResource(R.string.reminder_offer_one)
                    else -> stringResource(R.string.reminder_offer_days, day)
                }
            ReminderAction(offer, "bell", "reminder-accept", accent) {
                store.set((own ?: ReminderOverride()).copy(on = true), thing)
                changed(wantsNotices = true)
            }
            ReminderAction(R.string.reminder_choose, "slider.horizontal.3", "reminder-change", accent) { editing = true }
        }
        if (own != null) {
            ReminderAction(R.string.reminder_as_list, "arrow.uturn.backward", "reminder-as-list", accent) {
                store.set(null as ReminderOverride?, thing)
                changed(wantsNotices = false)
            }
        }
        if (next != null && notificationsOff) {
            ReminderNote(stringResource(R.string.reminder_off))
            ReminderAction(R.string.reminder_open_settings, "gear", "reminder-settings", accent) {
                context.startActivity(ClearlistNotifications.settingsIntent(context))
            }
        }
    }
    if (editing) {
        ItemReminderSheet(
            startOn = own?.on ?: true,
            startDays = own?.daysBefore ?: settings.daysBefore,
            startTime = own?.time ?: settings.time,
            save = { chosen, days, time ->
                // What is off has no timing of its own to keep.
                val next = (own ?: ReminderOverride()).copy(on = chosen, daysBefore = days.takeIf { chosen }, time = time.takeIf { chosen })
                store.set(next, thing)
                changed(wantsNotices = chosen)
            },
            onDismiss = { editing = false },
        )
    }
}

/** Snooze and dismiss, for the reminder that just came or else the next one of these dates'. */
@Composable
private fun ReminderAnswers(
    reminders: ItemDateReminders,
    store: DateReminderStore,
    thing: UUID,
    pending: ItemDateReminders.Pending,
    me: String?,
    now: Long,
    zone: ZoneId,
    accent: Color,
    answer: (ItemReminder, SnoozeChoice?) -> Unit,
) {
    var choosing by rememberSaveable(thing.toString()) { mutableStateOf(false) }
    val moment = Instant.ofEpochSecond(now)

    fun withEnd(reminder: ItemReminder?) =
        reminder?.let { reminders.open(pending.item, pending.list, it, me, moment, zone)?.let { end -> it to end } }
    val target = withEnd(reminders.delivered(thing, pending.item, now)) ?: withEnd(pending.reminders.firstOrNull())
    if (target != null) {
        val (reminder, end) = target
        val choices = reminders.choices(pending.item, pending.list, now, end, zone)
        if (choices.isNotEmpty()) {
            ReminderAction(R.string.reminder_snooze, "zzz", "reminder-snooze", accent) { choosing = !choosing }
            if (choosing) {
                for ((choice, _) in choices) {
                    val (title, tag) =
                        when (choice) {
                            SnoozeChoice.HOUR -> R.string.reminder_in_hour to "reminder-snooze-hour"
                            SnoozeChoice.EVENING -> R.string.reminder_evening to "reminder-snooze-evening"
                            SnoozeChoice.TOMORROW -> R.string.reminder_tomorrow to "reminder-snooze-tomorrow"
                            SnoozeChoice.WEEK -> R.string.reminder_week to "reminder-snooze-week"
                        }
                    ReminderAction(title, "clock", tag, accent) {
                        choosing = false
                        answer(reminder, choice)
                    }
                }
            }
        }
    }
    pending.reminders.firstOrNull()?.let { coming ->
        ReminderAction(R.string.reminder_dismiss_next, "bell.slash", "reminder-dismiss", accent) { answer(coming, null) }
    }
}

@Composable
private fun ReminderAction(
    title: Int,
    symbol: String,
    tag: String,
    accent: Color,
    onClick: () -> Unit,
) = ReminderAction(stringResource(title), symbol, tag, accent, onClick)

@Composable
private fun ReminderAction(
    title: String,
    symbol: String,
    tag: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 17f, accent)
        BasicText(title, style = appText(15f, accent))
    }
}

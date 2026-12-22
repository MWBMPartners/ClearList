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
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.designsystem.component.ItemReminderSheet
import com.mwbm.clearlist.core.designsystem.component.ReminderNote
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ReminderOverride
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What has passed, and the item's reminder. Nothing for an item with no date that can remind. */
@Composable
internal fun ItemReminderRows(
    whenWhere: WhenWhere,
    item: ListItem,
    facts: ItemFacts,
    list: ClearList?,
    accent: Color,
) {
    if (facts.dates.none { it.role in ItemDates.ROLES && it.basis?.isFirm == true }) return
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
    val own = remember(revision, item.id) { store.override(item.id) }
    val on = own?.on ?: settings.on
    val trial = (own ?: ReminderOverride()).copy(on = true)
    val next = ItemDates.reminders(item.id.toString(), facts, settings, since = now, now = now, zone = zone, override = trial).firstOrNull()
    Column(Modifier.fillMaxWidth()) {
        if (on) {
            val moment =
                next?.let {
                    DateTimeFormatter
                        .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                        .format(Instant.ofEpochSecond(it.at).atZone(zone))
                }
            ReminderNote(moment?.let { stringResource(R.string.reminder_next, it) } ?: stringResource(R.string.reminder_none))
            ReminderAction(R.string.reminder_change, "bell.badge", "reminder-change", accent) { editing = true }
        } else if (next != null) {
            val days = own?.daysBefore ?: settings.daysBefore
            val offer =
                when (val day = days.singleOrNull()) {
                    null -> stringResource(R.string.reminder_offer_several)
                    0 -> stringResource(R.string.reminder_offer_on_day)
                    1 -> stringResource(R.string.reminder_offer_one)
                    else -> stringResource(R.string.reminder_offer_days, day)
                }
            ReminderAction(offer, "bell", "reminder-accept", accent) {
                store.set((own ?: ReminderOverride()).copy(on = true), item.id)
                changed(wantsNotices = true)
            }
            ReminderAction(R.string.reminder_choose, "slider.horizontal.3", "reminder-change", accent) { editing = true }
        }
        if (own != null) {
            ReminderAction(R.string.reminder_as_list, "arrow.uturn.backward", "reminder-as-list", accent) {
                store.set(null as ReminderOverride?, item.id)
                changed(wantsNotices = false)
            }
        }
        if (on && notificationsOff) {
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
                store.set(next, item.id)
                changed(wantsNotices = chosen)
            },
            onDismiss = { editing = false },
        )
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

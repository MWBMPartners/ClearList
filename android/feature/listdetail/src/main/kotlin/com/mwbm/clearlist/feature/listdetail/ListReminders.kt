package com.mwbm.clearlist.feature.listdetail

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.designsystem.component.ListDateRemindersSheet
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import java.util.UUID

/** A list's date reminders: kept as they change, and armed again. */
@Composable
internal fun ListRemindersSheet(
    whenWhere: WhenWhere,
    list: UUID,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var settings by remember(list) { mutableStateOf(whenWhere.reminders.settings(list)) }
    var off by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            off = !granted
            whenWhere.reschedule()
        }
    ListDateRemindersSheet(
        settings = settings,
        notificationsOff = off,
        onChange = { new ->
            val turnedOn = new.on && !settings.on
            settings = new
            whenWhere.reminders.set(new, list)
            if (turnedOn && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                off = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            whenWhere.reschedule()
        },
        onOpenSettings = { context.startActivity(ClearlistNotifications.settingsIntent(context)) },
        onDismiss = onDismiss,
    )
}

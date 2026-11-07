package com.mwbm.clearlist.core.platform

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.mwbm.clearlist.core.data.NotificationPrompt

/** Whether the app asks for notifications, and has: the app provides it; without one nothing is asked. */
public val LocalNotificationPrompt: ProvidableCompositionLocal<NotificationPrompt?> = staticCompositionLocalOf { null }

/**
 * Asks for permission to post notifications once [ask] is true, the first time only (iOS `ListAlerts.enable(prompting:
 * true)` calling `requestAuthorizationIfNeeded`, which prompts while the answer is undetermined and never again). Only
 * Android 13 and later ask; nothing is asked once the app may post, or without [LocalNotificationPrompt].
 */
@Composable
public fun AskForNotifications(ask: Boolean) {
    val prompt = LocalNotificationPrompt.current ?: return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), prompt::answered)
    LaunchedEffect(ask) {
        if (!ask || prompt.hasAsked) return@LaunchedEffect
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) return@LaunchedEffect
        prompt.asking()
        launcher.launch(permission)
    }
}

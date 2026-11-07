package com.mwbm.clearlist.core.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** The microphone for the add bar's dictation (iOS `AVAudioApplication.recordPermission` and its prompt). */
public object MicrophoneAccess {
    /** Whether the app may record now. */
    public fun isAllowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * The app's page in Android's settings, where its microphone can be allowed (iOS `UIApplication.openSettingsURLString`,
     * which opens the app's own page in Settings).
     */
    public fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Asking for the microphone when the mic is tapped (iOS `VoiceInputService.start`'s `requestRecordPermission`): the
 * function returned runs [onAllowed] at once when the app may record, else shows Android's RECORD_AUDIO prompt and runs
 * [onAllowed] or [onRefused] with the answer. Once the person has refused for good Android answers without a prompt,
 * so [onRefused] runs at once, as iOS's denied status throws straight away. Nothing runs if the screen has gone.
 */
@Composable
public fun rememberMicrophoneAccess(
    onAllowed: () -> Unit,
    onRefused: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val allowed by rememberUpdatedState(onAllowed)
    val refused by rememberUpdatedState(onRefused)
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) allowed() else refused()
        }
    return remember(context, launcher) {
        { if (MicrophoneAccess.isAllowed(context)) allowed() else launcher.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

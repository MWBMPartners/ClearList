package com.mwbm.clearlist.feature.inbox

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxCaptureTemp
import com.mwbm.clearlist.core.data.inbox.InboxShareCapture
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.glass
import com.mwbm.clearlist.feature.receipts.CameraAccess
import com.mwbm.clearlist.feature.receipts.ReceiptCameraScreen
import com.mwbm.clearlist.feature.receipts.openAppSettings
import com.mwbm.clearlist.feature.receipts.rememberCameraOpener
import com.mwbm.clearlist.feature.receipts.rememberCameraXSession
import com.mwbm.clearlist.feature.receipts.rememberHasCamera

// The Smart Inbox's in-app capture entry (S2-07; iOS ViewsInboxCapture.swift): an "Add" menu on the sheet's bar with Files, Photos and
// Scan Document, and one honest line under the bar while it saves and after ("Saved on device", never "sent").
// Identifiers (iOS): inbox-add, inbox-add-files, inbox-add-photos, inbox-add-scan, inbox-capture-status.

public const val INBOX_ADD_TAG: String = "inbox-add"
public const val INBOX_ADD_FILES_TAG: String = "inbox-add-files"
public const val INBOX_ADD_PHOTOS_TAG: String = "inbox-add-photos"
public const val INBOX_ADD_SCAN_TAG: String = "inbox-add-scan"
public const val INBOX_CAPTURE_STATUS_TAG: String = "inbox-capture-status"

/** What the Add menu's entries do; [scan] is null on a device with no camera (iOS offers its scanner only where it is supported). */
internal class InboxCaptureActions(
    val files: () -> Unit = {},
    val photos: () -> Unit = {},
    val scan: (() -> Unit)? = {},
)

/**
 * The pickers behind the Add menu, and the camera over the sheet while it is open. The system's own pickers need no storage or
 * photo permission; the camera asks for its own, as the receipt scanner does. Each choice is copied into the cache by [model] and
 * saved there (the sheet being closed meanwhile doesn't lose it).
 */
@Composable
internal fun rememberInboxCaptureActions(model: InboxCaptureModel): InboxCaptureActions {
    val context = LocalContext.current
    val files =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) model.load { InboxPickedFiles.copy(context, uris, InboxCaptureTemp.FILE) }
        }
    val photos =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(InboxShareCapture.MAX_ITEMS)) { uris ->
            if (uris.isNotEmpty()) model.load { InboxPickedFiles.copy(context, uris, InboxCaptureTemp.PHOTO) }
        }
    val hasCamera = rememberHasCamera()
    val cameraState = rememberSaveable { mutableStateOf<CameraAccess?>(null) }
    var cameraAccess by cameraState
    val openCamera = rememberCameraOpener(cameraState)
    cameraAccess?.let { access ->
        ReceiptCameraScreen(
            access = access,
            session = rememberCameraXSession(),
            onPhoto = { bitmap ->
                cameraAccess = null
                model.load { InboxPickedFiles.page(bitmap, 1, context.cacheDir) }
            },
            onCancel = { cameraAccess = null },
            onOpenSettings = { context.openAppSettings() },
        )
    }
    return remember(model, files, photos, hasCamera, openCamera) {
        InboxCaptureActions(
            files = { files.launch(arrayOf("application/pdf", "image/*")) },
            photos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            scan = if (hasCamera) openCamera else null,
        )
    }
}

/** The "Add" button (a menu) for the sheet's bar. Off while a capture runs (iOS `.disabled(model.isSaving)`). */
@Composable
internal fun InboxAddButton(
    enabled: Boolean,
    actions: InboxCaptureActions,
    modifier: Modifier = Modifier,
    initiallyOpen: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(initiallyOpen) }
    val label = stringResource(R.string.inbox_add)
    Box(modifier) {
        Box(
            Modifier
                .size(44.dp)
                .glass(CircleShape)
                .clip(CircleShape)
                .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button) { open = true }
                .testTag(INBOX_ADD_TAG)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Symbol("plus", 17f, if (enabled) colors.text else colors.textSecondary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(
                title: Int,
                symbol: String,
                tag: String,
                action: () -> Unit,
            ) = DropdownMenuItem(
                text = { Text(stringResource(title), color = colors.text) },
                onClick = {
                    open = false
                    action()
                },
                trailingIcon = { Symbol(symbol, 17f, colors.text) },
                modifier = Modifier.testTag(tag),
            )
            entry(R.string.inbox_add_files, "folder", INBOX_ADD_FILES_TAG, actions.files)
            entry(R.string.inbox_add_photos, "photo.on.rectangle.angled", INBOX_ADD_PHOTOS_TAG, actions.photos)
            actions.scan?.let { scan -> entry(R.string.inbox_add_scan, "doc.viewfinder", INBOX_ADD_SCAN_TAG, scan) }
        }
    }
}

/** One honest line while saving and after: "Saved on device", never "sent" or "received" (iOS `InboxCaptureStatus`). */
@Composable
internal fun InboxCaptureStatus(state: InboxCaptureState) {
    if (state == InboxCaptureState.Idle) return
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag(INBOX_CAPTURE_STATUS_TAG)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state) {
            InboxCaptureState.Saving -> {
                CircularProgressIndicator(Modifier.size(14.dp), color = colors.textSecondary, strokeWidth = 2.dp)
                BasicText(stringResource(R.string.inbox_capture_saving), style = appText(12f, colors.textSecondary))
            }
            is InboxCaptureState.Done -> BasicText(state.message, style = appText(12f, colors.textSecondary))
            InboxCaptureState.Idle -> Unit
        }
    }
}

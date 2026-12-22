package com.mwbm.clearlist.feature.inbox

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.PhotoPlaces
import com.mwbm.clearlist.core.data.inbox.InboxAppCapture
import com.mwbm.clearlist.core.data.inbox.InboxAppResult
import com.mwbm.clearlist.core.data.inbox.InboxCaptureTemp
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxReadsBlocks
import com.mwbm.clearlist.core.data.inbox.InboxShareCapture
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SmartCaptureSlot
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.CapturePlace
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.model.CaptureOrigin
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.receipts.CameraAccess
import com.mwbm.clearlist.feature.receipts.ReceiptCameraScreen
import com.mwbm.clearlist.feature.receipts.openAppSettings
import com.mwbm.clearlist.feature.receipts.rememberCameraOpener
import com.mwbm.clearlist.feature.receipts.rememberCameraXSession
import com.mwbm.clearlist.feature.receipts.rememberHasCamera
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

// ClearList V2 (A12, UNI-01; iOS ViewsSmartCapture.swift): one button to add from the camera, the photo library, a file or
// the clipboard, with no type to choose first. It goes through the Smart Inbox's own capture, says so once, and leaves the
// person where they were. Started on a list, project, trip or item, the capture says so. Identifiers (iOS): capture-add,
// capture-camera, capture-library, capture-files, capture-paste, capture-status, capture-status-close.
//
// Android has no document scanner of its own: "Take Photo" opens the camera the receipt scanner uses, which scans a page too.

public const val CAPTURE_ADD_TAG: String = "capture-add"
public const val CAPTURE_STATUS_TAG: String = "capture-status"

/** The app's [SmartCaptureSlot]. [onOpenSettings] is where Smart filing is turned on. */
public class InboxSmartCapture(
    private val onOpenSettings: () -> Unit,
) : SmartCaptureSlot {
    @Composable
    override fun Button(
        origin: CaptureOrigin?,
        titled: Boolean,
        modifier: Modifier,
    ) {
        SmartCaptureButton(hiltViewModel<SmartCaptureViewModel>(key = "capture-${origin?.id}"), origin, titled, onOpenSettings, modifier)
    }
}

/** One screen's capture: the Smart Inbox's, with where it was started. */
@HiltViewModel
public class SmartCaptureViewModel
    @Inject
    constructor(
        private val outbox: InboxOutbox,
        private val auth: AuthClient,
        private val settings: AppSettings,
        private val sidecars: InboxSidecarReader,
        private val upload: InboxUploadTrigger,
        private val store: InboxStore,
        private val prefs: PreferenceStore,
        private val places: PhotoPlaces,
    ) : ViewModel() {
        /** Where the next capture is started. */
        internal var origin: CaptureOrigin? = null

        /** A position being read for the photo just taken. */
        private class Taken(
            val at: Long,
            val fix: Deferred<PlaceMatch.Fix?>,
        )

        private var taken: Taken? = null

        /** What is kept once the capture is saved: its id, the reading and the words read on the photo. */
        private var noted: (() -> Unit)? = null

        /** Whether the person lets ClearList note where their photos are taken. */
        internal var notesPlace: Boolean
            get() = CaptureLocationStore.isOn(prefs)
            set(on) = CaptureLocationStore.setOn(prefs, on)

        internal fun mayReadPlace(): Boolean = places.isAllowed()

        /** The camera took a photo: the position is read once, now, and only if the person turned that on. */
        internal fun photographed() {
            taken =
                if (notesPlace && places.isAllowed()) {
                    Taken(System.currentTimeMillis() / 1000, viewModelScope.async { places.reading() })
                } else {
                    null
                }
        }

        /** Another kind of capture starts: a photo's place never goes with it. */
        internal fun forgetPhoto() {
            taken = null
        }

        private fun capture(): InboxAppCapture {
            val place = taken.also { taken = null }
            val id = UUID.randomUUID()
            val lines = CopyOnWriteArrayList<String>()
            val account = scope()
            noted =
                place?.let {
                    {
                        viewModelScope.launch {
                            val fix = it.fix.await() ?: return@launch
                            if (!CapturePlace.usable(fix, it.at)) return@launch
                            CaptureLocationStore(prefs, account)
                                .add(CaptureLocationStore.Record(id.toString(), fix = fix, takenAt = it.at, lines = lines.toList()))
                        }
                    }
                }
            return InboxAppCapture(
                outbox,
                scope = ::scope,
                smartFilingEnabled = { InboxSmartFiling.isEnabled(settings) },
                sidecars = sidecars,
                // Only a server that says `universal` takes an origin; any other refuses the whole envelope (§19.8).
                origin = origin?.takeIf { store.state.value.universal }?.let { InboxEnvelope.Origin(it.kind, it.id) },
                readCodes = true,
                readBlocks = InboxReadsBlocks.isOn(settings),
                captureId = id,
                onRead = place?.let { { text -> lines.addAll(text.lines()) } },
            )
        }

        internal val model =
            InboxCaptureModel(
                viewModelScope,
                capture = ::capture,
                afterSave = {
                    noted?.also { noted = null }?.invoke()
                    runCatching { upload.kick() }
                },
            )

        private fun scope(): String = auth.accountScope.takeIf { auth.isAuthenticated } ?: InboxAppCapture.GUEST_SCOPE

        /** Why nothing can be captured now, in the words of iOS's alert, or null. */
        internal fun refusal(): Refusal? =
            when {
                !auth.isAuthenticated -> Refusal.SIGN_IN
                !InboxSmartFiling.isEnabled(settings) -> Refusal.SMART_FILING_OFF
                else -> null
            }

        internal enum class Refusal { SIGN_IN, SMART_FILING_OFF }
    }

@Composable
private fun SmartCaptureButton(
    viewModel: SmartCaptureViewModel,
    origin: CaptureOrigin?,
    titled: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val model = viewModel.model
    val state by model.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<SmartCaptureViewModel.Refusal?>(null) }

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
    val nothingToPaste = stringResource(R.string.capture_nothing_to_paste)
    cameraAccess?.let { access ->
        Dialog(onDismissRequest = { cameraAccess = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize()) {
                ReceiptCameraScreen(
                    access = access,
                    session = rememberCameraXSession(),
                    onPhoto = { bitmap ->
                        cameraAccess = null
                        viewModel.photographed()
                        model.load { InboxPickedFiles.page(bitmap, 1, context.cacheDir) }
                    },
                    onCancel = { cameraAccess = null },
                    onOpenSettings = { context.openAppSettings() },
                )
            }
        }
    }

    var notesPlace by remember { mutableStateOf(viewModel.notesPlace) }
    var locationRefused by remember { mutableStateOf(false) }
    val location =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
            if (answers.values.none { it }) locationRefused = true
        }

    fun start(action: () -> Unit) {
        open = false
        viewModel.forgetPhoto()
        viewModel.origin = origin
        val why = viewModel.refusal()
        if (why == null) action() else refused = why
    }

    val label = stringResource(R.string.capture_add)
    Box(modifier) {
        val shape = if (titled) RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius) else CircleShape
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .widthIn(min = 44.dp)
                .clip(shape)
                .clickable(
                    enabled = state != InboxCaptureState.Saving,
                    interactionSource = null,
                    indication = ripple(),
                    role = Role.Button,
                ) { open = true }
                .testTag(CAPTURE_ADD_TAG)
                .semantics(mergeDescendants = true) { contentDescription = label },
            horizontalArrangement = if (titled) Arrangement.spacedBy(8.dp) else Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("camera", 17f, colors.accent)
            if (titled) BasicText(label, style = appText(15f, colors.accent))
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
                onClick = { start(action) },
                trailingIcon = { Symbol(symbol, 17f, colors.text) },
                modifier = Modifier.testTag(tag),
            )
            if (hasCamera) entry(R.string.capture_take_photo, "camera", "capture-camera", openCamera)
            entry(R.string.capture_choose_photos, "photo", "capture-library") {
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            entry(R.string.capture_choose_files, "folder", "capture-files") { files.launch(arrayOf("application/pdf", "image/*")) }
            entry(R.string.capture_paste, "doc.on.clipboard", "capture-paste") { paste(context, model, nothingToPaste) }
            if (hasCamera) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.capture_note_place), color = colors.text) },
                    onClick = {
                        open = false
                        notesPlace = !notesPlace
                        viewModel.notesPlace = notesPlace
                        if (notesPlace && !viewModel.mayReadPlace()) {
                            location.launch(
                                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                            )
                        }
                    },
                    trailingIcon = { Symbol(if (notesPlace) "checkmark" else "location", 17f, colors.text) },
                    modifier = Modifier.testTag("capture-location").semantics { toggleableState = ToggleableState(notesPlace) },
                )
            }
        }
        CaptureStatus(state, model::dismissStatus)
    }

    if (locationRefused) {
        val close = { locationRefused = false }
        Prompt(
            title = stringResource(R.string.capture_location_off),
            onDismiss = close,
            buttons = {
                PromptButton(stringResource(R.string.capture_not_now), close)
                PromptButton(stringResource(R.string.capture_open_settings), {
                    close()
                    context.openAppSettings()
                })
            },
        ) { PromptMessage(stringResource(R.string.capture_location_off_body)) }
    }

    refused?.let { why ->
        val close = { refused = null }
        Prompt(
            title = stringResource(R.string.capture_refused_title),
            onDismiss = close,
            buttons = {
                PromptButton(stringResource(R.string.capture_not_now), close)
                PromptButton(stringResource(R.string.capture_open_settings), {
                    close()
                    onOpenSettings()
                })
            },
        ) {
            PromptMessage(
                if (why == SmartCaptureViewModel.Refusal.SIGN_IN) InboxAppResult.SIGN_IN else InboxAppResult.SMART_FILING_OFF,
            )
        }
    }
}

/** What is on the clipboard, read only when the person taps Paste (iOS `InboxCaptureModel.paste`). */
private fun paste(
    context: Context,
    model: InboxCaptureModel,
    nothing: String,
) {
    val clip: ClipData? = context.getSystemService(ClipboardManager::class.java)?.primaryClip
    val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
    val uri: Uri? = item?.uri?.takeIf { context.contentResolver.getType(it)?.startsWith("image/") == true }
    val text = item?.text?.toString() ?: item?.uri?.takeIf { uri == null && it.scheme?.startsWith("http") == true }?.toString()
    when {
        uri != null -> model.load { InboxPickedFiles.copy(context, listOf(uri), InboxCaptureTemp.PHOTO) }
        !text.isNullOrBlank() -> model.savePasted(text)
        else -> model.report(nothing)
    }
}

/** The one line while saving and after, at the foot of the window (iOS `SmartCaptureScreen.status`). */
@Composable
private fun CaptureStatus(
    state: InboxCaptureState,
    onDismiss: () -> Unit,
) {
    if (state == InboxCaptureState.Idle) return
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    LaunchedEffect(state) {
        if (state is InboxCaptureState.Done) {
            val talkBack = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            delay(if (talkBack) 30_000 else 5_000)
            onDismiss()
        }
    }
    val foot =
        remember {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset = IntOffset((windowSize.width - popupContentSize.width) / 2, windowSize.height - popupContentSize.height)
            }
        }
    Popup(popupPositionProvider = foot) {
        Row(
            Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .styledCard()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .testTag(CAPTURE_STATUS_TAG)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val words = if (state is InboxCaptureState.Done) state.message else stringResource(R.string.inbox_capture_saving)
            BasicText(words, Modifier.weight(1f, fill = false), style = appText(15f, colors.text))
            if (state is InboxCaptureState.Done) {
                val close = stringResource(R.string.inbox_original_close)
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .testTag("capture-status-close")
                        .semantics { contentDescription = close },
                    contentAlignment = Alignment.Center,
                ) {
                    Symbol("xmark", 15f, colors.textSecondary)
                }
            }
        }
    }
}

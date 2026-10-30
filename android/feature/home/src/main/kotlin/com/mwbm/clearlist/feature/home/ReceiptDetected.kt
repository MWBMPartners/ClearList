package com.mwbm.clearlist.feature.home

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ReceiptPhotoDetection
import com.mwbm.clearlist.core.data.ReceiptPhotoLibrary
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock
import javax.inject.Inject

/** What Home's receipt-detected card shows (iOS `autoDetectReceipts && receiptDetector.showBanner`). */
public data class ReceiptDetectedState(
    /** The photo the card offers, while Settings ▸ Find Receipts in Photos is on. */
    val photo: LibraryPhoto? = null,
    /** The photo library has to be asked for (the system prompt shows, then [ReceiptDetectedViewModel.accessAnswered]). */
    val accessRequest: Int? = null,
)

/**
 * Find Receipts in Photos for one Home (iOS `HomeView`'s `@StateObject receiptDetector`, ViewsHomeView.swift:125-126,
 * :153-156, :266-274): it looks when Home shows, follows Settings ▸ Find Receipts in Photos (iOS `.onChange`, not at
 * first), and hands the photo found to the scanner on Scan ([ReceiptPhotoDetection]).
 */
@HiltViewModel
public class ReceiptDetectedViewModel
    @Inject
    constructor(
        settings: AppSettings,
        library: ReceiptPhotoLibrary,
        preferences: PreferenceStore,
        clock: Clock,
    ) : ViewModel() {
        private val detection = ReceiptPhotoDetection(settings, library, preferences, clock, viewModelScope)

        public val state: StateFlow<ReceiptDetectedState> =
            combine(detection.state, settings.flow(AppSetting.AUTO_DETECT_RECEIPTS)) { found, on ->
                ReceiptDetectedState(photo = found.detected?.takeIf { on && found.showBanner }, accessRequest = found.accessRequest)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ReceiptDetectedState())

        init {
            viewModelScope.launch { settings.flow(AppSetting.AUTO_DETECT_RECEIPTS).drop(1).collect(detection::preferenceDidChange) }
        }

        /** Home shown (iOS `.task`): looks once, if it's time to. */
        public fun shown() {
            detection.scanRecentPhotosIfNeeded()
        }

        /** The system prompt for [request] closed. */
        public fun accessAnswered(request: Int) {
            detection.accessAnswered(request)
        }

        /** The card's ✕. */
        public fun dismiss() {
            detection.dismissDetected()
        }

        /** The card's Scan: the photo to scan, now never offered again. */
        public fun scan(): LibraryPhoto? = detection.acceptDetected()
    }

/** Loads a photo's thumbnail for the card (the app's own unless a test gives others). */
public fun interface ReceiptThumbnails {
    public suspend fun load(uri: String): ImageBitmap?
}

/** The card's thumbnails: the content resolver's, unless a test provides its own. */
public val LocalReceiptThumbnails: androidx.compose.runtime.ProvidableCompositionLocal<ReceiptThumbnails?> =
    staticCompositionLocalOf { null }

@Composable
private fun receiptThumbnails(): ReceiptThumbnails {
    LocalReceiptThumbnails.current?.let { return it }
    val context = LocalContext.current
    return remember(context) { ReceiptThumbnails { uri -> context.thumbnail(uri) } }
}

/** A photo at about the card's size: the system's thumbnail from Android 10, else the photo decoded smaller. */
private suspend fun Context.thumbnail(uri: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        try {
            val parsed = Uri.parse(uri)
            val bitmap =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(parsed, Size(THUMBNAIL_PIXELS, THUMBNAIL_PIXELS), null)
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMBNAIL_PIXELS) sample *= 2
                    contentResolver.openInputStream(parsed)?.use {
                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                    }
                }
            bitmap?.asImageBitmap()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

private const val THUMBNAIL_PIXELS = 192

/**
 * Home's part of Find Receipts in Photos, while [viewModel] is given: it looks as Home shows, and shows the system
 * prompt for the photo library when the detector asks (once per request, so a rotation doesn't ask again), telling it
 * when the prompt has closed.
 */
@Composable
internal fun ReceiptDetectionEffects(viewModel: ReceiptDetectedViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.shown() }
    var launched by rememberSaveable { mutableStateOf<Int?>(null) }
    val prompt =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            launched?.let(viewModel::accessAnswered)
        }
    LaunchedEffect(state.accessRequest) {
        val request = state.accessRequest ?: return@LaunchedEffect
        if (launched == request) return@LaunchedEffect
        launched = request
        prompt.launch(PhotoLibraryPermissions.requested(Build.VERSION.SDK_INT).toTypedArray())
    }
}

/**
 * Receipt detected (iOS `receiptDetectedBanner`, ViewsHomeView.swift:631-678): the photo at 48 with 8-point corners
 * (once it has loaded), "Receipt detected" and "Found a receipt in your photos", Scan in the call-to-action capsule and
 * an ✕ ("Dismiss detected receipt") on systemGray4; the style's card padded 12, inset 16 sideways and 8 above and below.
 */
@Composable
internal fun ReceiptDetectedCard(
    photo: LibraryPhoto,
    onScan: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val thumbnails = receiptThumbnails()
    val thumbnail by produceState<ImageBitmap?>(null, photo.uri, thumbnails) { value = thumbnails.load(photo.uri) }
    Box(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .homeCard()
            .padding(12.dp)
            .testTag(RECEIPT_DETECTED_TAG),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            thumbnail?.let {
                Image(
                    it,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(stringResource(R.string.home_receipt_detected), style = appText(15f, colors.text, FontWeight.SemiBold))
                BasicText(stringResource(R.string.home_receipt_found), style = appText(13f, colors.textSecondary))
            }
            BasicText(
                stringResource(R.string.home_receipt_scan),
                Modifier
                    .clip(StyleMetrics.Capsule)
                    .background(colors.cta, StyleMetrics.Capsule)
                    .clickable(role = Role.Button, onClick = onScan)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                style = appText(14f, colors.onCta, FontWeight.SemiBold),
            )
            val dismiss = stringResource(R.string.home_dismiss_detected_receipt)
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(tokens.system.gray4, CircleShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = dismiss },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark", 12f, colors.textSecondary) }
        }
    }
}

internal const val RECEIPT_DETECTED_TAG: String = "receipt-detected"

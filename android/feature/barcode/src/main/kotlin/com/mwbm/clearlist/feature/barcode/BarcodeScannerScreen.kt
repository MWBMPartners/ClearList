package com.mwbm.clearlist.feature.barcode

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.BarcodeScanSession
import com.mwbm.clearlist.core.designsystem.ClearlistColors
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import kotlin.math.min

/**
 * The add bar's barcode scanner over everything (iOS `BarcodeScannerSheet` in a `fullScreenCover`,
 * ViewsBarcodeScannerSheet.swift): the camera asked for the first time (refused, restricted or missing, it says so);
 * each code it reads is looked up on Open Food Facts, and the product found closes the scanner and goes to [onScanned]
 * (iOS `dismiss()` then `onScanned`). Cancel or Back closes it ([onDismiss]) and drops a lookup under way.
 */
@Composable
public fun BarcodeScanner(
    onScanned: (BarcodeProduct) -> Unit,
    onDismiss: () -> Unit,
    viewModel: BarcodeScannerViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var access by remember { mutableStateOf<CameraAccess?>(null) }
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            access = if (granted) CameraAccess.GRANTED else CameraAccess.DENIED
        }
    val scanned by rememberUpdatedState(onScanned)
    val dismissed by rememberUpdatedState(onDismiss)
    DisposableEffect(viewModel) {
        viewModel.shown()
        onDispose { viewModel.close() }
    }
    LaunchedEffect(viewModel) {
        // Asks for the camera the first time, as iOS's `CameraAccess.check` does; a device without one says so.
        access = viewModel.camera.hardware(context)
            ?: if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                CameraAccess.GRANTED
            } else {
                ask.launch(Manifest.permission.CAMERA)
                null
            }
    }
    LaunchedEffect(viewModel) {
        viewModel.found.collect { product ->
            dismissed()
            scanned(product)
        }
    }
    val status by viewModel.status.collectAsStateWithLifecycle()
    val close = {
        viewModel.close()
        dismissed()
    }
    FullScreen(onBack = close) {
        BarcodeScannerScreen(
            access = access,
            status = status,
            camera = { viewModel.camera.Viewfinder(Modifier.fillMaxSize(), viewModel::detected) },
            onCancel = close,
            onOpenSettings = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
        )
    }
}

/**
 * The scanner as iOS draws it, always dark: with the camera, its live view under a dimmed frame with white corner
 * marks (`ScannerOverlay`) and the status pill at the foot ("Point at a product barcode", "Looking up product…" or
 * why nothing was found); without it, black with what's wrong (`cameraUnavailableView`). Cancel at the top right.
 */
@Composable
internal fun BarcodeScannerScreen(
    access: CameraAccess?,
    status: BarcodeScanSession.Status,
    camera: @Composable () -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val inPlace = LocalSheetsInPlace.current
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (access == CameraAccess.GRANTED) {
            camera()
            ScannerOverlay()
        } else if (access != null) {
            // Centred in the safe area, as a `ContentUnavailableView` is.
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (inPlace ==
                            null
                        ) {
                            Modifier.windowInsetsPadding(WindowInsets.statusBars)
                        } else {
                            Modifier.padding(top = inPlace.topInset)
                        },
                    ).then(
                        if (inPlace ==
                            null
                        ) {
                            Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                        } else {
                            Modifier.padding(bottom = inPlace.bottomInset)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) { CameraUnavailable(access, onOpenSettings) }
        }
        Column(
            Modifier
                .fillMaxSize()
                .then(
                    if (inPlace ==
                        null
                    ) {
                        Modifier.windowInsetsPadding(WindowInsets.statusBars)
                    } else {
                        Modifier.padding(top = inPlace.topInset)
                    },
                ).then(
                    if (inPlace ==
                        null
                    ) {
                        Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    } else {
                        Modifier.padding(bottom = inPlace.bottomInset)
                    },
                ),
        ) {
            Box(Modifier.align(Alignment.End).padding(16.dp)) { CancelButton(onCancel) }
            Box(Modifier.weight(1f))
            if (access == CameraAccess.GRANTED) {
                StatusPill(status, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 50.dp))
            }
        }
    }
}

/** iOS's Cancel: 17 pt medium, white, on a capsule of `.ultraThinMaterial` at 60%. */
@Composable
private fun CancelButton(onClick: () -> Unit) {
    Box(
        Modifier
            .background(CANCEL_GLASS, CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) { BasicText(stringResource(R.string.barcode_cancel), style = text(17f, FontWeight.Medium)) }
}

/** The pill at the foot (iOS `statusPill`): what the scanner is doing, 15 pt medium on black at 55%. */
@Composable
private fun StatusPill(
    status: BarcodeScanSession.Status,
    modifier: Modifier = Modifier,
) {
    val error = status.error
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (status.isLookingUp) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            status.isLookingUp -> {
                CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                BasicText(stringResource(R.string.barcode_looking_up), style = text(15f, FontWeight.Medium))
            }
            error != null -> {
                Symbol("exclamationmark.circle.fill", 15f, ORANGE)
                BasicText(error, style = text(15f, FontWeight.Medium))
            }
            else -> {
                Symbol("barcode.viewfinder", 15f, Color.White)
                BasicText(stringResource(R.string.barcode_point), style = text(15f, FontWeight.Medium))
            }
        }
    }
}

/**
 * iOS `ScannerOverlay`: everything but a rounded box dimmed to 50% black, the box 65% of the width (at most 260 pt)
 * and 20 pt above the middle, with a white corner mark at each corner.
 */
@Composable
private fun ScannerOverlay() {
    val density = LocalDensity.current
    Canvas(Modifier.fillMaxSize()) {
        val box = min(size.width * 0.65f, with(density) { 260.dp.toPx() })
        val centre = Offset(size.width / 2, size.height / 2 - with(density) { 20.dp.toPx() })
        val frame = Rect(centre.x - box / 2, centre.y - box / 2, centre.x + box / 2, centre.y + box / 2)
        val corner = with(density) { 14.dp.toPx() }
        val dim =
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addRoundRect(RoundRect(frame, CornerRadius(corner)))
            }
        drawPath(dim, Color.Black.copy(alpha = 0.5f))
        // iOS's `CornerBracket` in a 28 pt frame centred on each corner, turned a quarter more for each.
        val mark = with(density) { 28.dp.toPx() }
        val stroke = Stroke(width = with(density) { 3.dp.toPx() }, cap = StrokeCap.Butt, join = StrokeJoin.Miter)
        listOf(frame.topLeft to 0f, frame.topRight to 90f, frame.bottomRight to 180f, frame.bottomLeft to 270f).forEach { (point, angle) ->
            rotate(angle, point) {
                val left = point.x - mark / 2
                val top = point.y - mark / 2
                val bracket =
                    Path().apply {
                        moveTo(left, top + mark * 0.4f)
                        lineTo(left, top)
                        lineTo(left + mark * 0.4f, top)
                    }
                drawPath(bracket, Color.White, style = stroke)
            }
        }
    }
}

/**
 * Without the camera (iOS `ScannerCameraArea`'s notice, ViewsComponentsScannerCamera.swift:389-414): the camera glyph
 * (34, white at 80%), what's wrong (headline, white) and why (subheadline, white at 70%), 8 apart in 24 of padding,
 * and, 14 below, when it was refused, Open Settings with its gear.
 */
@Composable
private fun CameraUnavailable(
    access: CameraAccess,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (title, message) =
        when (access) {
            CameraAccess.DENIED -> R.string.barcode_denied_title to R.string.barcode_denied_message
            CameraAccess.RESTRICTED -> R.string.barcode_restricted_title to R.string.barcode_restricted_message
            else -> R.string.barcode_unavailable_title to R.string.barcode_unavailable_message
        }
    // The style's dark colours (iOS's app-wide `.tint`, the scanner being dark).
    val colors = ClearlistColors.of(ClearlistTheme.tokens.style, darkMode = true)
    Column(
        modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            // One element for TalkBack, as iOS combines the notice (the glyph is decorative).
            Modifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Symbol("camera.viewfinder", 34f, Color.White.copy(alpha = 0.8f))
            BasicText(
                stringResource(title),
                Modifier.semantics { heading() },
                style = text(17f, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
            )
            BasicText(
                stringResource(message),
                style = text(15f, FontWeight.Normal, Color.White.copy(alpha = 0.7f)).copy(textAlign = TextAlign.Center),
            )
        }
        if (access == CameraAccess.DENIED) {
            // `.borderedProminent` in the app's tint, the style's accent, its label and gear in the colour that reads on it.
            Row(
                Modifier
                    .background(colors.accent, CircleShape)
                    .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onOpenSettings)
                    .padding(horizontal = 13.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("gear", 15f, colors.onAccentFill)
                BasicText(stringResource(R.string.barcode_open_settings), style = text(17f, FontWeight.Normal, colors.onAccentFill))
            }
        }
    }
}

/** An SF Symbol at [pointSize]: Material glyphs fill about four fifths of their box, so the box is 1.25 × the size. */
@Composable
private fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
) {
    SymbolIcon(symbol, null, tint, Modifier, with(LocalDensity.current) { (pointSize * 1.25f).sp.toDp() })
}

@Composable
private fun text(
    size: Float,
    weight: FontWeight,
    color: Color = Color.White,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/**
 * Over everything (iOS's `fullScreenCover`): a full-screen dialog window of its own with no dim, its bars' icons light.
 * Back asks [onBack]. Under the design system's in-place sheets (tests and screenshots) it's drawn where it's composed.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FullScreen(
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (LocalSheetsInPlace.current != null) {
        Box(Modifier.fillMaxSize()) { content() }
        return
    }
    Dialog(
        onDismissRequest = onBack,
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.let {
                it.setDimAmount(0f)
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
            onDispose {}
        }
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() }
    }
}

/** SwiftUI's orange in dark mode. */
private val ORANGE = Color(0xFFFF9F0A)

/** `.ultraThinMaterial` at 60% over the camera's dark, as iOS draws it over black. */
private val CANCEL_GLASS = Color(0xFF131313)

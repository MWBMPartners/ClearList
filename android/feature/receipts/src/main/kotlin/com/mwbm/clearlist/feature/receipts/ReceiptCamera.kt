package com.mwbm.clearlist.feature.receipts

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mwbm.clearlist.core.designsystem.component.FullScreen
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Whether the camera may be used: asked for at Scan Paper Receipt or Take a Photo, with the system's prompt. */
public enum class CameraAccess {
    GRANTED,
    DENIED,
}

/** Whether the device has a camera: the scanners offer theirs only then (iOS `isSourceTypeAvailable(.camera)`). */
@Composable
public fun rememberHasCamera(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
}

/**
 * What a scanner's camera button does (Scan Paper Receipt, Take a Photo): with the camera allowed it opens ([camera]
 * becomes GRANTED, and the scanner shows [ReceiptCameraScreen]); else the system asks, and refused it opens to say so
 * (DENIED). Back from the settings with the camera allowed, it works.
 */
@Composable
public fun rememberCameraOpener(camera: MutableState<CameraAccess?>): () -> Unit {
    val context = LocalContext.current

    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    LifecycleResumeEffect(camera.value) {
        if (camera.value == CameraAccess.DENIED && allowed()) camera.value = CameraAccess.GRANTED
        onPauseOrDispose {}
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            camera.value = if (granted) CameraAccess.GRANTED else CameraAccess.DENIED
        }
    return remember(context, permission, camera) {
        {
            if (allowed()) camera.value = CameraAccess.GRANTED else permission.launch(Manifest.permission.CAMERA)
        }
    }
}

/** This app's page in the system settings, where a refused camera is turned back on. */
public fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** A camera showing what it sees and taking a photo; CameraX's in the app ([rememberCameraXSession]). */
public interface CameraSession {
    @Composable
    public fun Viewfinder(modifier: Modifier)

    /** A photo, upright, or null when the camera couldn't take one. */
    public suspend fun capture(): Bitmap?
}

/**
 * The camera for Scan Paper Receipt (iOS opens UIKit's camera picker, `UIImagePickerController(sourceType: .camera)`,
 * ViewsComponentsImagePicker.swift:13-40): the live view, Cancel and the shutter (TalkBack: "Take Picture"); then the
 * photo with Retake and Use Photo ([onPhoto]), as UIKit asks. Refused the camera ([access] DENIED), it says so with iOS's
 * camera wording and opens the app's settings ([onOpenSettings]). The photo stays in memory: none is ever saved.
 * [initialPhoto] shows a taken photo at once, for screenshots.
 */
@Composable
public fun ReceiptCameraScreen(
    access: CameraAccess,
    session: CameraSession,
    onPhoto: (Bitmap) -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit,
    initialPhoto: Bitmap? = null,
) {
    var taken by remember { mutableStateOf(initialPhoto) }
    var capturing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    FullScreen(onBack = { if (taken != null) taken = null else onCancel() }) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .then(
                    if (LocalSheetsInPlace.current ==
                        null
                    ) {
                        Modifier.windowInsetsPadding(WindowInsets.statusBars)
                    } else {
                        Modifier.padding(top = 62.dp)
                    },
                ),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val photo = taken
                when {
                    access == CameraAccess.DENIED -> CameraRefused(onOpenSettings)
                    photo != null ->
                        Image(
                            remember(photo) { photo.asImageBitmap() },
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    // UIKit's photo frame is 3:4, under a strip for the flash.
                    else ->
                        Box(
                            Modifier
                                .padding(top = 44.dp)
                                .fillMaxWidth()
                                .aspectRatio(3f / 4f)
                                .align(Alignment.TopCenter),
                        ) {
                            session.Viewfinder(Modifier.fillMaxSize())
                        }
                }
            }
            CameraBar(
                taken = taken != null,
                canShoot = access == CameraAccess.GRANTED && !capturing,
                onCancel = onCancel,
                onShoot = {
                    capturing = true
                    scope.launch {
                        taken = session.capture()
                        capturing = false
                    }
                },
                onRetake = { taken = null },
                onUsePhoto = { taken?.let(onPhoto) },
            )
        }
    }
}

/** The camera's foot: Cancel and the shutter, or Retake and Use Photo once a photo is taken. */
@Composable
private fun CameraBar(
    taken: Boolean,
    canShoot: Boolean,
    onCancel: () -> Unit,
    onShoot: () -> Unit,
    onRetake: () -> Unit,
    onUsePhoto: () -> Unit,
) {
    val inPlace = LocalSheetsInPlace.current
    Box(
        Modifier
            .fillMaxWidth()
            .then(
                if (inPlace ==
                    null
                ) {
                    Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                } else {
                    Modifier.padding(bottom = inPlace.bottomInset)
                },
            ).height(BAR_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        if (taken) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                CameraTextButton(stringResource(R.string.camera_retake), onRetake)
                CameraTextButton(stringResource(R.string.camera_use_photo), onUsePhoto)
            }
        } else {
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                CameraTextButton(stringResource(R.string.scanner_cancel), onCancel)
            }
            val label = stringResource(R.string.camera_take_picture)
            Box(
                Modifier
                    .size(78.dp)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(8.dp)
                    .background(if (canShoot) Color.White else Color.White.copy(alpha = 0.4f), CircleShape)
                    .clickable(
                        enabled = canShoot,
                        interactionSource = null,
                        indication = ripple(bounded = false),
                        role = Role.Button,
                        onClick = onShoot,
                    ).semantics { contentDescription = label },
            )
        }
    }
}

@Composable
private fun CameraTextButton(
    text: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = appText(17f, Color.White)) }
}

/**
 * The camera refused (iOS's camera wording: the barcode scanner's "Camera Access Needed" over the camera's usage
 * description, ViewsBarcodeScannerSheet.swift:117-131 and Info.plist), with Open Settings.
 */
@Composable
private fun CameraRefused(onOpenSettings: () -> Unit) {
    Column(
        Modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol("camera.fill", 44f, Color(0x99EBEBF5))
        BasicText(
            stringResource(R.string.camera_access_needed),
            Modifier.semantics { heading() },
            style = appText(20f, Color.White, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        BasicText(stringResource(R.string.camera_usage), style = appText(15f, Color(0x99EBEBF5)).copy(textAlign = TextAlign.Center))
        Box(
            Modifier
                .padding(top = 4.dp)
                .background(Color(0xFF0091FF), CircleShape)
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onOpenSettings)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) { BasicText(stringResource(R.string.camera_open_settings), style = appText(15f, Color.White, FontWeight.SemiBold)) }
    }
}

private val BAR_HEIGHT = 140.dp

/** CameraX's back camera with its preview and still capture, bound while the viewfinder shows. */
@Composable
public fun rememberCameraXSession(): CameraSession {
    val context = LocalContext.current
    return remember(context) { CameraXSession(context.applicationContext) }
}

private class CameraXSession(
    private val context: Context,
) : CameraSession {
    private var request by mutableStateOf<SurfaceRequest?>(null)
    private var imageCapture: ImageCapture? = null

    @Composable
    override fun Viewfinder(modifier: Modifier) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(owner) {
            val provider =
                try {
                    ProcessCameraProvider.awaitInstance(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The camera service isn't there: the live view stays black, Cancel still closes.
                    return@LaunchedEffect
                }
            val preview = Preview.Builder().build().also { it.setSurfaceProvider { surface -> request = surface } }
            val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
            try {
                // The back camera, as UIKit's picker opens; a device with only a front one uses that.
                val bound =
                    listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).any { selector ->
                        try {
                            provider.bindToLifecycle(owner, selector, preview, capture)
                            true
                        } catch (_: IllegalArgumentException) {
                            false
                        } catch (_: IllegalStateException) {
                            false
                        }
                    }
                if (bound) imageCapture = capture
                awaitCancellation()
            } finally {
                imageCapture = null
                request = null
                provider.unbind(preview, capture)
            }
        }
        // Drawn in the window (a TextureView), not behind it: the camera is a dialog window of its own, and a SurfaceView
        // behind it showed nothing on a device.
        request?.let { CameraXViewfinder(surfaceRequest = it, modifier = modifier, implementationMode = ImplementationMode.EMBEDDED) }
    }

    override suspend fun capture(): Bitmap? {
        val capture = imageCapture ?: return null
        return suspendCancellableCoroutine { continuation ->
            capture.takePicture(
                Dispatchers.Default.asExecutor(),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val photo =
                            try {
                                ReceiptBitmaps.rotated(image.toBitmap(), image.imageInfo.rotationDegrees)
                            } catch (_: OutOfMemoryError) {
                                null
                            } finally {
                                image.close()
                            }
                        continuation.resume(photo)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        continuation.resume(null)
                    }
                },
            )
        }
    }
}

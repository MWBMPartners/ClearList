package com.mwbm.clearlist.feature.barcode

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.mwbm.clearlist.core.featureslogic.ScannedCodes
import com.mwbm.clearlist.core.featureslogic.ScannedFormat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import java.util.concurrent.Executors
import javax.inject.Inject

/** Whether the scanner may use the camera (iOS `CameraAccess`). */
public enum class CameraAccess {
    GRANTED,

    /** Refused: Open Settings. */
    DENIED,

    /** A device policy turns the camera off (iOS `.restricted`). */
    RESTRICTED,

    /** No camera at all. */
    UNAVAILABLE,
}

/** The scanner's camera: the live view, reading codes as they come into it (iOS `BarcodeCameraView`). */
public interface BarcodeCamera {
    /** Whether the device has a camera, and may use it, before asking for permission (iOS `CameraAccess.check`). */
    public fun hardware(context: Context): CameraAccess?

    /** The live view, filling [modifier]; each code read goes to [onCode] on the main thread. */
    @Composable
    public fun Viewfinder(
        modifier: Modifier,
        onCode: (String) -> Unit,
    )
}

/**
 * CameraX's back camera with ML Kit reading what it sees (iOS `AVCaptureSession` with `AVCaptureMetadataOutput`): the
 * kinds iOS reads (EAN-13, EAN-8, UPC-E, Code 128, and UPC-A, which AVFoundation reads as an EAN-13: [ScannedCodes]),
 * bound while the viewfinder shows. Once it goes, a read already on its way is dropped (iOS `isActive`).
 */
public class MlKitBarcodeCamera
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : BarcodeCamera {
        override fun hardware(context: Context): CameraAccess? {
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) return CameraAccess.UNAVAILABLE
            val policy = context.getSystemService(DevicePolicyManager::class.java)
            if (policy?.getCameraDisabled(null) == true) return CameraAccess.RESTRICTED
            return null
        }

        // `ImageProxy.image`, which ML Kit reads frames from (CameraX's documented way, `InputImage.fromMediaImage`).
        @androidx.annotation.OptIn(ExperimentalGetImage::class)
        @Composable
        override fun Viewfinder(
            modifier: Modifier,
            onCode: (String) -> Unit,
        ) {
            val owner = LocalLifecycleOwner.current
            var request by remember { mutableStateOf<SurfaceRequest?>(null) }
            val reads by rememberUpdatedState(onCode)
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
                val scanner = BarcodeScanning.getClient(OPTIONS)
                val frames = Executors.newSingleThreadExecutor()
                val main = ContextCompat.getMainExecutor(context)
                var active = true
                val analysis =
                    ImageAnalysis
                        .Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                analysis.setAnalyzer(frames) { frame ->
                    val image = frame.image
                    if (image == null) {
                        frame.close()
                        return@setAnalyzer
                    }
                    scanner
                        .process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
                        .addOnSuccessListener(main) { codes ->
                            // Reads queued as the scanner closes must not start a lookup.
                            if (active) codes.firstNotNullOfOrNull(MlKitCodes::value)?.let(reads)
                        }.addOnCompleteListener { frame.close() }
                }
                try {
                    // The back camera, as iOS's `AVCaptureDevice.default(for: .video)`; a device with only a front one uses that.
                    listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).any { selector ->
                        try {
                            provider.bindToLifecycle(owner, selector, preview, analysis)
                            true
                        } catch (_: IllegalArgumentException) {
                            false
                        } catch (_: IllegalStateException) {
                            false
                        }
                    }
                    awaitCancellation()
                } finally {
                    active = false
                    request = null
                    analysis.clearAnalyzer()
                    provider.unbind(preview, analysis)
                    scanner.close()
                    frames.shutdown()
                }
            }
            // Drawn in the window (a TextureView), not behind it: the scanner is a dialog window of its own.
            request?.let { CameraXViewfinder(surfaceRequest = it, modifier = modifier, implementationMode = ImplementationMode.EMBEDDED) }
        }

        private companion object {
            val OPTIONS: BarcodeScannerOptions =
                BarcodeScannerOptions
                    .Builder()
                    .setBarcodeFormats(
                        Barcode.FORMAT_EAN_13,
                        Barcode.FORMAT_EAN_8,
                        Barcode.FORMAT_UPC_A,
                        Barcode.FORMAT_UPC_E,
                        Barcode.FORMAT_CODE_128,
                    ).build()
        }
    }

/** A code ML Kit read, as the scanner looks it up ([ScannedCodes]); null for a kind it doesn't read or one with no text. */
public object MlKitCodes {
    public fun value(barcode: Barcode): String? {
        val raw = barcode.rawValue ?: return null
        return format(barcode.format)?.let { ScannedCodes.value(it, raw) }
    }

    public fun format(mlKit: Int): ScannedFormat? =
        when (mlKit) {
            Barcode.FORMAT_EAN_13 -> ScannedFormat.EAN_13
            Barcode.FORMAT_EAN_8 -> ScannedFormat.EAN_8
            Barcode.FORMAT_UPC_A -> ScannedFormat.UPC_A
            Barcode.FORMAT_UPC_E -> ScannedFormat.UPC_E
            Barcode.FORMAT_CODE_128 -> ScannedFormat.CODE_128
            else -> null
        }
}

/** The app's camera; tests replace it (Robolectric has no camera and no ML Kit). */
@Module
@InstallIn(SingletonComponent::class)
public interface BarcodeCameraModule {
    @Binds
    public fun barcodeCamera(camera: MlKitBarcodeCamera): BarcodeCamera
}

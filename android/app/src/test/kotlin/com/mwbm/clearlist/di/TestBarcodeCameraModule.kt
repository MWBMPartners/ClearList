package com.mwbm.clearlist.di

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.mwbm.clearlist.feature.barcode.BarcodeCamera
import com.mwbm.clearlist.feature.barcode.BarcodeCameraModule
import com.mwbm.clearlist.feature.barcode.CameraAccess
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/** Robolectric has no camera and no ML Kit: the graph's barcode camera is a [TestBarcodeCamera] a test reads codes with. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [BarcodeCameraModule::class])
object TestBarcodeCameraModule {
    @Provides
    @Singleton
    fun testBarcodeCamera(): TestBarcodeCamera = TestBarcodeCamera()

    @Provides
    fun barcodeCamera(camera: TestBarcodeCamera): BarcodeCamera = camera
}

/** A camera that sees nothing until a test [read]s a code into it, while its live view shows. */
class TestBarcodeCamera : BarcodeCamera {
    /** What the device has: a camera, unless a test says otherwise. */
    var access: CameraAccess? = null
    private var onCode: ((String) -> Unit)? = null

    val isShowing: Boolean get() = onCode != null

    fun read(code: String) {
        checkNotNull(onCode) { "The camera isn't showing" }(code)
    }

    override fun hardware(context: Context): CameraAccess? = access

    @Composable
    override fun Viewfinder(
        modifier: Modifier,
        onCode: (String) -> Unit,
    ) {
        this.onCode = onCode
        Box(modifier.background(Color.Black))
    }
}

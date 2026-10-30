package com.mwbm.clearlist.core.platform

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mwbm.clearlist.core.featureslogic.ShakeDetector

/**
 * Shakes of the phone (iOS's `motionShake`, which UIKit sends the screen in front; Android has no such event): the
 * accelerometer, read every 20 ms (`SENSOR_DELAY_GAME`, so a swing isn't missed) into a [ShakeDetector], while
 * [listening] and the screen is in front (resumed), so nothing reads the sensor otherwise. [onShake] runs on the main
 * thread for each shake. A phone without an accelerometer never shakes.
 */
@Composable
public fun ListenForShakes(
    listening: Boolean,
    onShake: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val shaken by rememberUpdatedState(onShake)
    DisposableEffect(listening, lifecycle, context) {
        if (!listening) return@DisposableEffect onDispose {}
        val sensors = ShakeSensor(context) { shaken() }
        val observer =
            LifecycleEventObserver { _, _ ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) sensors.start() else sensors.stop()
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sensors.stop()
        }
    }
}

/** The accelerometer's readings into a [ShakeDetector] between [start] and [stop]. */
internal class ShakeSensor(
    context: Context,
    private val onShake: () -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val accelerometer: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var detector: ShakeDetector? = null

    fun start() {
        if (detector != null || accelerometer == null) return
        detector = ShakeDetector()
        manager?.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (detector == null) return
        detector = null
        manager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val detector = detector ?: return
        if (event.sensor?.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3) return
        val (x, y, z) = event.values
        // The reading's own time (nanoseconds since boot), so a late delivery doesn't squeeze two swings together.
        if (detector.reading(event.timestamp / 1_000_000, x, y, z)) onShake()
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit
}

package com.mwbm.clearlist.core.platform

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.SensorBuilder
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensorManager

/**
 * Shakes from Android's accelerometer on a screen (Robolectric's SensorManager): the screen listens only while it's in
 * front and asked to, every reading's own time goes to the detector, and a phone shaken to and fro is one shake where a
 * single jolt is none.
 */
@RunWith(AndroidJUnit4::class)
class ShakeSensorTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val accelerometer = SensorBuilder.newBuilder().setType(Sensor.TYPE_ACCELEROMETER).build()
    private var shakes = 0
    private var listening by mutableStateOf(true)

    @Before
    fun addAccelerometer() {
        shadowOf(sensors).addSensor(accelerometer)
    }

    @After
    fun reset() {
        ShadowSensorManager.reset()
    }

    private fun show() {
        compose.setContent { ListenForShakes(listening) { shakes++ } }
        compose.waitForIdle()
    }

    /** A reading [millis] after boot, in m/s² with gravity. */
    private fun reading(
        millis: Long,
        x: Float,
        y: Float = SensorManager.STANDARD_GRAVITY,
        z: Float = 0f,
    ) = compose.runOnUiThread {
        shadowOf(sensors).sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(accelerometer, floatArrayOf(x, y, z)).setTimestamp(millis * 1_000_000).build(),
        )
    }

    private fun swingAt(millis: Long) {
        reading(millis, 30f)
        reading(millis + 20, 0f)
    }

    private val isListening get() = shadowOf(sensors).listeners.isNotEmpty()

    @Test
    fun `two swings within a second are a shake, a single jolt isn't`() {
        show()
        assertTrue(isListening)
        swingAt(1_000)
        assertEquals(0, shakes)
        swingAt(1_125)
        assertEquals(1, shakes)
        // A jolt three seconds later: one swing, no shake.
        swingAt(4_000)
        assertEquals(1, shakes)
    }

    @Test
    fun `the readings' own times count, not when they arrive`() {
        show()
        swingAt(1_000)
        // Delivered now, but read 1.2 s after the first swing: too slow for a shake.
        swingAt(2_200)
        assertEquals(0, shakes)
    }

    @Test
    fun `it reads the sensor only while asked and in front`() {
        listening = false
        show()
        assertFalse(isListening)
        listening = true
        compose.waitForIdle()
        assertTrue(isListening)

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertFalse("paused", isListening)
        swingAt(1_000)
        swingAt(1_100)
        assertEquals(0, shakes)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertTrue(isListening)

        listening = false
        compose.waitForIdle()
        assertFalse(isListening)
    }

    @Test
    fun `a phone without an accelerometer never listens`() {
        ShadowSensorManager.reset()
        shadowOf(sensors).removeSensor(accelerometer)
        show()
        assertFalse(isListening)
    }
}

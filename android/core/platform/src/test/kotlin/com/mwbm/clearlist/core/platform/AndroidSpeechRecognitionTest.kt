package com.mwbm.clearlist.core.platform

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SpeechRecognition
import com.mwbm.clearlist.testing.screenshot.MainLooper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.util.Locale

/**
 * Android's recogniser behind the add bar's mic, on Robolectric's `SpeechRecognizer`: the on-device one where Android
 * 12+ has it (iOS `requiresOnDeviceRecognition` when supported), the device's own otherwise and when the on-device one
 * can't take the language; partial results in the device's language; how each way a session ends is reported; and a
 * cancelled session's late reports never reach the screen.
 */
@RunWith(AndroidJUnit4::class)
class AndroidSpeechRecognitionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val heard = mutableListOf<String>()
    private val ends = mutableListOf<SpeechRecognition.End>()
    private val listener =
        object : SpeechRecognition.Listener {
            override fun heard(text: String) {
                heard += text
            }

            override fun ended(end: SpeechRecognition.End) {
                ends += end
            }
        }
    private val recognition = AndroidSpeechRecognition(context) { Locale.UK }

    @After
    fun reset() {
        ShadowSpeechRecognizer.reset()
    }

    /** The device has a recogniser app (the default `SpeechRecognizer` finds it as a RecognitionService). */
    private fun installRecognizerApp() {
        val component = ComponentName("com.google.android.tts", "com.google.android.tts.RecognitionService")
        val packages = shadowOf(context.packageManager)
        packages.addServiceIfNotPresent(component)
        packages.addIntentFilterForService(component, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    /** The recogniser's own messages (its listener, its start) are handled on the main thread. */
    private fun latest() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).also { MainLooper.idle() }

    private fun results(vararg texts: String) =
        Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*texts)) }

    @Test
    fun `the on-device recogniser listens with partial results in the device's language and reports what it hears`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        assertTrue(recognition.start(listener))

        val intent = latest().lastRecognizerIntent
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
        assertEquals("en-GB", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))

        latest().triggerOnReadyForSpeech(Bundle())
        latest().triggerOnPartialResults(results("milk", "mill"))
        latest().triggerOnPartialResults(results("milk and eggs"))
        latest().triggerOnResults(results("milk and eggs, bread"))
        assertEquals(listOf("milk", "milk and eggs", "milk and eggs, bread"), heard)
        assertEquals(listOf(SpeechRecognition.End.FINISHED), ends)
        assertTrue(latest().isDestroyed)
    }

    @Test
    @Config(sdk = [30])
    fun `before Android 12, or without an on-device recogniser, the device's own recogniser listens`() {
        assertFalse("no recogniser at all", recognition.start(listener))
        installRecognizerApp()
        assertTrue(recognition.start(listener))
        latest().triggerOnReadyForSpeech(Bundle())
        latest().triggerOnPartialResults(results("tea"))
        assertEquals(listOf("tea"), heard)
    }

    @Test
    fun `the on-device recogniser without the language gives way to the device's own`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        installRecognizerApp()
        recognition.start(listener)
        val onDevice = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        shadowOf(onDevice).triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        val fallback = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        assertNotSame(onDevice, fallback)
        assertTrue(shadowOf(onDevice).isDestroyed)
        assertEquals(emptyList<SpeechRecognition.End>(), ends)
        latest().triggerOnReadyForSpeech(Bundle())
        latest().triggerOnResults(results("bread"))
        assertEquals(listOf("bread"), heard)
        assertEquals(listOf(SpeechRecognition.End.FINISHED), ends)
    }

    @Test
    fun `an error before listening fails the start, after it ends the session, and a refused microphone says so`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        recognition.start(listener)
        latest().triggerOnError(SpeechRecognizer.ERROR_AUDIO)
        assertEquals(listOf(SpeechRecognition.End.FAILED_TO_START), ends)

        recognition.start(listener)
        latest().triggerOnReadyForSpeech(Bundle())
        latest().triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(SpeechRecognition.End.FINISHED, ends.last())

        recognition.start(listener)
        latest().triggerOnError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        assertEquals(SpeechRecognition.End.NOT_ALLOWED, ends.last())
        assertEquals(3, ends.size)
    }

    @Test
    fun `a cancelled session stops at once and its late reports are dropped`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        recognition.start(listener)
        val cancelled = latest()
        cancelled.triggerOnReadyForSpeech(Bundle())
        cancelled.triggerOnPartialResults(results("milk"))
        recognition.cancel()
        assertTrue(cancelled.isDestroyed)
        cancelled.triggerOnPartialResults(results("milk and"))
        cancelled.triggerOnError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals(listOf("milk"), heard)
        assertEquals(emptyList<SpeechRecognition.End>(), ends)

        // A new session replaces the last.
        recognition.start(listener)
        assertNotSame(cancelled, latest())
    }
}

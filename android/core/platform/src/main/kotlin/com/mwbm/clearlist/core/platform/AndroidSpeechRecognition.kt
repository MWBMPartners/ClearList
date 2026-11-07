package com.mwbm.clearlist.core.platform

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.mwbm.clearlist.core.data.SpeechRecognition
import java.util.Locale

/**
 * Android's speech recogniser for the add bar's mic (iOS `VoiceInputService`, ServicesVoiceInputService.swift). Like
 * iOS, which keeps dictation on the device whenever the language supports it (`requiresOnDeviceRecognition =
 * supportsOnDeviceRecognition`), it uses the on-device recogniser where Android 12+ has one, falling back once to the
 * device's default recogniser when the on-device one can't take the language; with partial results, in the device's
 * language (iOS `Locale.autoupdatingCurrent`). The app must hold RECORD_AUDIO before [start] (the screen asks). Use
 * from the main thread; the recogniser reports there.
 */
public class AndroidSpeechRecognition(
    private val context: Context,
    /** The device's language now (read at each start, as iOS's locale follows the settings). */
    private val locale: () -> Locale = Locale::getDefault,
) : SpeechRecognition {
    private var recognizer: SpeechRecognizer? = null

    override fun start(listener: SpeechRecognition.Listener): Boolean {
        cancel()
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) return false
        listen(listener, onDevice)
        return true
    }

    override fun cancel() {
        val running = recognizer ?: return
        recognizer = null
        running.cancel()
        running.destroy()
    }

    private fun listen(
        listener: SpeechRecognition.Listener,
        onDevice: Boolean,
    ) {
        val created =
            if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        recognizer = created
        created.setRecognitionListener(Session(created, listener, onDevice))
        created.startListening(intent())
    }

    private fun intent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)

    /** One recogniser's reports, passed on while it's still the one listening. */
    private inner class Session(
        private val owner: SpeechRecognizer,
        private val listener: SpeechRecognition.Listener,
        private val onDevice: Boolean,
    ) : RecognitionListener {
        /** The recogniser is listening (iOS's audio engine running): an error now ends the session, not its start. */
        private var listening = false

        private val isCurrent get() = recognizer === owner

        override fun onReadyForSpeech(params: Bundle?) {
            listening = true
        }

        override fun onBeginningOfSpeech() {
            listening = true
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isCurrent) return
            best(partialResults)?.let(listener::heard)
        }

        override fun onResults(results: Bundle?) {
            if (!isCurrent) return
            best(results)?.let(listener::heard)
            finish(SpeechRecognition.End.FINISHED)
        }

        override fun onError(error: Int) {
            if (!isCurrent) return
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) return finish(SpeechRecognition.End.NOT_ALLOWED)
            if (listening) return finish(SpeechRecognition.End.FINISHED)
            // The on-device recogniser can't take the language: the device's own recogniser, as iOS uses its server.
            if (onDevice && error in LANGUAGE_ERRORS && SpeechRecognizer.isRecognitionAvailable(context)) {
                recognizer = null
                owner.destroy()
                listen(listener, onDevice = false)
                return
            }
            finish(SpeechRecognition.End.FAILED_TO_START)
        }

        private fun finish(end: SpeechRecognition.End) {
            recognizer = null
            owner.destroy()
            listener.ended(end)
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onEvent(
            eventType: Int,
            params: Bundle?,
        ) = Unit
    }

    private companion object {
        /** `ERROR_LANGUAGE_NOT_SUPPORTED` and `ERROR_LANGUAGE_UNAVAILABLE` (Android 12). */
        val LANGUAGE_ERRORS = setOf(12, 13)

        fun best(results: Bundle?): String? = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
    }
}

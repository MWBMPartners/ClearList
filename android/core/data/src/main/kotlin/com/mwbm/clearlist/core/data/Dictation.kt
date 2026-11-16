package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemNameSplitting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The device's speech recogniser (iOS `SFSpeechRecognizer` with its audio engine, ServicesVoiceInputService.swift):
 * Android's `SpeechRecognizer`, on the device where it can be, with partial results. One session at a time; a session
 * reports to its own [Listener] on the main thread until it ends or is cancelled.
 */
public interface SpeechRecognition {
    /** Starts listening; false, with nothing started, when there's no recogniser (iOS `recognizerUnavailable`). */
    public fun start(listener: Listener): Boolean

    /** Ends the session now, without waiting for its final words (iOS `stopRecording`, which cancels the task). */
    public fun cancel()

    /** How a session ended. */
    public enum class End {
        /** It finished: a final result, silence, or nothing it could make out (iOS `isFinal` or an error once running). */
        FINISHED,

        /** It never got going: no microphone, the recogniser busy or unable to start (iOS `start()` throwing). */
        FAILED_TO_START,

        /** The microphone isn't the app's to use (iOS `VoiceInputError.permissionDenied`). */
        NOT_ALLOWED,
    }

    public interface Listener {
        /** The best transcription so far (iOS `bestTranscription.formattedString`), partial or final. */
        public fun heard(text: String)

        /** The session is over. */
        public fun ended(end: End)
    }
}

/**
 * Adding items by voice from the add bar (iOS `VoiceInputService` and `AddItemPanel`'s dictation,
 * ViewsListDetailView.swift:2694, :2756-2769, :2885-2933). [toggle] is the mic: it starts a session, or stops the one
 * recording and adds what was heard. While recording, [state]'s transcript is what has been heard so far, which the add
 * bar shows. When a session ends, however it ends (the mic, the recogniser finishing, [stop] as the screen or the app
 * goes), what was heard is split by iOS's rules ([ItemNameSplitting]: commas, semicolons, new lines, "and", "also") and
 * handed to [addItems]; if it added any, [onCleared] (the bar empties). [onStarted] when a session starts recording
 * (iOS stops showing the mic tip), [onFailed] when it couldn't (iOS's error haptic), [onNotAllowed] when the microphone
 * was refused (iOS's "Microphone Access Required"). Asking for the microphone happens before [toggle] starts a session:
 * that's the screen's. Use from the main thread.
 */
public class Dictation(
    private val recognition: SpeechRecognition,
    /** Adds the names; true when it added any (iOS `onVoiceItems`). */
    private val addItems: (List<String>) -> Boolean,
    private val onStarted: () -> Unit = {},
    private val onFailed: () -> Unit = {},
    private val onNotAllowed: () -> Unit = {},
    private val onCleared: () -> Unit = {},
) {
    /** Whether a session is recording (iOS `isRecording`, the mic red and pulsing) and what it has heard so far. */
    public data class State(
        val isRecording: Boolean = false,
        val transcript: String = "",
    )

    private val current = MutableStateFlow(State())
    public val state: StateFlow<State> get() = current.asStateFlow()

    /** The session recording now; a late report from any other is ignored (iOS checks `self.request === req`). */
    private var session: Session? = null

    private inner class Session : SpeechRecognition.Listener {
        override fun heard(text: String) {
            if (session === this) current.value = current.value.copy(transcript = text)
        }

        override fun ended(end: SpeechRecognition.End) {
            if (session !== this) return
            stopRecording()
            when (end) {
                SpeechRecognition.End.FINISHED -> Unit
                SpeechRecognition.End.FAILED_TO_START -> onFailed()
                SpeechRecognition.End.NOT_ALLOWED -> onNotAllowed()
            }
        }
    }

    /** The mic (iOS `toggleDictation`): stops the session recording and adds what it heard, else starts one. */
    public fun toggle() {
        if (current.value.isRecording) {
            // Cleared before stopping, so stopping doesn't add it a second time.
            val transcript = current.value.transcript
            current.value = current.value.copy(transcript = "")
            stopRecording()
            finish(transcript)
        } else {
            start()
        }
    }

    /** The screen or the app going (iOS `stopDictation`): recording stops, and anything already heard is still added. */
    public fun stop() {
        if (current.value.isRecording) stopRecording()
    }

    private fun start() {
        stopRecording()
        val started = Session()
        session = started
        if (!recognition.start(started)) {
            session = null
            onFailed()
            return
        }
        current.value = State(isRecording = true, transcript = "")
        onStarted()
    }

    private fun stopRecording() {
        if (session != null) {
            session = null
            recognition.cancel()
        }
        if (!current.value.isRecording) return
        current.value = current.value.copy(isRecording = false)
        // iOS's `isRecording` observer: recognition over with words heard, they're added.
        val transcript = current.value.transcript
        if (transcript.isEmpty()) return
        current.value = current.value.copy(transcript = "")
        finish(transcript)
    }

    /** iOS `finishDictation`: the names heard, added; the bar clears once any were. */
    private fun finish(transcript: String) {
        val names = ItemNameSplitting.names(transcript)
        if (names.isNotEmpty() && addItems(names)) onCleared()
    }
}

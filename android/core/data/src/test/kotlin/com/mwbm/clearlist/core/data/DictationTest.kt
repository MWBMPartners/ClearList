package com.mwbm.clearlist.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The add bar's dictation (iOS `VoiceInputService` with `AddItemPanel`'s `toggleDictation`, `finishDictation` and the
 * `isRecording` observer, ViewsListDetailView.swift:2196-2209, :2302-2350): [FakeSpeechRecognition] stands in for Android's,
 * so each step of a session (heard so far, ended, failed to start, not allowed) is driven by the test.
 */
class DictationTest {
    private val recognition = FakeSpeechRecognition()
    private val added = mutableListOf<List<String>>()
    private val events = mutableListOf<String>()

    /** Adds what it's given unless [refuses] (a view-only list): iOS `onVoiceItems`. */
    private var refuses = false

    private val dictation =
        Dictation(
            recognition,
            addItems = { names ->
                added += names
                !refuses
            },
            onStarted = { events += "started" },
            onFailed = { events += "failed" },
            onNotAllowed = { events += "not allowed" },
            onCleared = { events += "cleared" },
        )

    private val state get() = dictation.state.value

    @Test
    fun `a session records, mirrors what's heard so far, and on ending adds the items split as iOS splits them`() {
        dictation.toggle()
        assertTrue(state.isRecording)
        assertEquals("", state.transcript)
        assertEquals(listOf("started"), events)

        recognition.listener.heard("milk")
        assertEquals("milk", state.transcript)
        recognition.listener.heard("milk and eggs, bread; also butter")
        assertTrue(state.isRecording)
        assertEquals(emptyList(), added)

        // The recogniser ends on its own (a final result, or silence): what was heard is added and the bar cleared.
        recognition.listener.ended(SpeechRecognition.End.FINISHED)
        assertFalse(state.isRecording)
        assertEquals("", state.transcript)
        assertEquals(listOf(listOf("milk", "eggs", "bread", "butter")), added)
        assertEquals(listOf("started", "cleared"), events)
    }

    @Test
    fun `tapping the mic while recording stops it and adds what was heard, once`() {
        dictation.toggle()
        recognition.listener.heard("apples and pears")
        dictation.toggle()
        assertFalse(state.isRecording)
        assertEquals(1, recognition.cancels)
        assertEquals(listOf(listOf("apples", "pears")), added)
        // The recogniser's late end of the session that was stopped changes nothing.
        recognition.listener.heard("apples and pears and plums")
        recognition.listener.ended(SpeechRecognition.End.FINISHED)
        assertEquals(1, added.size)
        assertEquals("", state.transcript)
    }

    @Test
    fun `leaving the screen or the app stops recording and still adds what was heard`() {
        dictation.toggle()
        recognition.listener.heard("tea")
        dictation.stop()
        assertFalse(state.isRecording)
        assertEquals(listOf(listOf("tea")), added)
        // Nothing was recording: nothing happens.
        dictation.stop()
        assertEquals(1, added.size)
    }

    @Test
    fun `nothing heard adds nothing, and nothing the list refuses clears the bar`() {
        dictation.toggle()
        recognition.listener.ended(SpeechRecognition.End.FINISHED)
        assertEquals(emptyList(), added)

        // Only separators: no names, so the list isn't asked.
        dictation.toggle()
        recognition.listener.heard(" , and ; ")
        recognition.listener.ended(SpeechRecognition.End.FINISHED)
        assertEquals(emptyList(), added)

        // The list took none (a view-only copy): the text heard stays in the bar.
        refuses = true
        dictation.toggle()
        recognition.listener.heard("crisps")
        recognition.listener.ended(SpeechRecognition.End.FINISHED)
        assertEquals(listOf(listOf("crisps")), added)
        assertEquals(listOf("started", "started", "started"), events)
    }

    @Test
    fun `no recogniser, or one that can't start, is the error haptic and nothing records`() {
        recognition.available = false
        dictation.toggle()
        assertFalse(state.isRecording)
        assertEquals(listOf("failed"), events)

        // It started, then failed before it was listening (no microphone, the recogniser busy).
        recognition.available = true
        dictation.toggle()
        recognition.listener.ended(SpeechRecognition.End.FAILED_TO_START)
        assertFalse(state.isRecording)
        assertEquals(listOf("failed", "started", "failed"), events)
        assertEquals(emptyList(), added)
    }

    @Test
    fun `the recogniser refusing the microphone is iOS's permission alert`() {
        dictation.toggle()
        recognition.listener.ended(SpeechRecognition.End.NOT_ALLOWED)
        assertFalse(state.isRecording)
        assertEquals(listOf("started", "not allowed"), events)
    }

    @Test
    fun `a new session replaces the last, whose late words are ignored`() {
        dictation.toggle()
        val first = recognition.listener
        first.heard("milk")
        dictation.toggle()
        dictation.toggle()
        val second = recognition.listener
        first.heard("stale")
        first.ended(SpeechRecognition.End.FINISHED)
        assertTrue(state.isRecording)
        assertEquals("", state.transcript)
        second.heard("eggs")
        second.ended(SpeechRecognition.End.FINISHED)
        assertEquals(listOf(listOf("milk"), listOf("eggs")), added)
    }
}

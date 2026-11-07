package com.mwbm.clearlist.core.data

/**
 * A speech recogniser a test drives: each [start] hands it the session's listener ([listener] is the latest), through
 * which the test reports what was heard and how the session ended. With [available] false there's no recogniser.
 */
public class FakeSpeechRecognition : SpeechRecognition {
    public var available: Boolean = true
    public val listeners: MutableList<SpeechRecognition.Listener> = mutableListOf()
    public var cancels: Int = 0
    public val listener: SpeechRecognition.Listener get() = listeners.last()

    override fun start(listener: SpeechRecognition.Listener): Boolean {
        if (!available) return false
        listeners += listener
        return true
    }

    override fun cancel() {
        cancels++
    }
}

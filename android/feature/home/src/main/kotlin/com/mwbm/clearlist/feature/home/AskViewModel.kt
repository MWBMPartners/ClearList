package com.mwbm.clearlist.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.SpeechRecognition
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.ask.AskActions
import com.mwbm.clearlist.core.data.ask.AskAppliedLedger
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskHome
import com.mwbm.clearlist.core.data.ask.AskReview
import com.mwbm.clearlist.core.data.ask.AskSession
import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.AskEditField
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.DictationText
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** The Ask field's microphone. */
internal data class AskVoice(
    val isRecording: Boolean = false,
    val problem: Problem? = null,
) {
    enum class Problem { NOT_ALLOWED, UNAVAILABLE }
}

/** "Add or ask anything…" on V2's Home and its sheet: [AskHome] for as long as the screen's owner lives. */
@HiltViewModel
public class AskViewModel
    @Inject
    constructor(
        actions: AskActions,
        clients: AskClients,
        prefs: PreferenceStore,
        auth: AuthClient,
        private val speech: SpeechRecognition,
        v2: V2Switch,
    ) : ViewModel() {
        // With ClearList V2 off there is no Ask: the server isn't asked whether it is there (D48).
        internal val home = AskHome(actions, { clients.current().takeIf { v2.isOn } }) { AskAppliedLedger(prefs, it) }

        /** ClearList V2 is on: Home's box also takes commands and questions. */
        internal val smart: StateFlow<Boolean> = v2.on.stateIn(viewModelScope, SharingStarted.Eagerly, v2.isOn)
        private var sending: Job? = null

        private val voiceFlow = MutableStateFlow(AskVoice())
        internal val voice: StateFlow<AskVoice> = voiceFlow.asStateFlow()

        /** The session dictating now; a late report from any other is ignored. */
        private var hearing: SpeechRecognition.Listener? = null

        private val unavailableFlow = MutableStateFlow<String?>(null)

        /** A shortcut's words when Ask couldn't open for them; "" for none. */
        internal val unavailable: StateFlow<String?> = unavailableFlow.asStateFlow()

        init {
            viewModelScope.launch {
                // Another account sees nothing of the last one's cards or questions.
                auth.account.map { it.lease.scope }.distinctUntilChanged().collect {
                    sending?.cancel()
                    stopDictating()
                    home.reset()
                    home.refresh()
                }
            }
        }

        /** Whether "Ask ClearList…" belongs in a menu: the server says Ask is there for this account. */
        public val offered: StateFlow<Boolean> =
            home.status
                .map { AskConsent.offersAsk(it) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, false)

        public fun refresh() {
            viewModelScope.launch { home.refresh() }
        }

        /** "Ask ClearList…" from a list or project, chosen and removable. Opening it sends nothing. */
        public fun openOn(listId: UUID) {
            viewModelScope.launch {
                if (!home.available) home.refresh()
                home.ask("", listOf(AskActions.id(listId)), composes = true)
            }
        }

        /** A launcher shortcut: the field, with [words] in it. They are never sent by being here. */
        public fun openShortcut(words: String) {
            viewModelScope.launch {
                // At a cold start the session may still be coming back.
                repeat(SHORTCUT_TRIES) {
                    if (home.available) return@repeat
                    home.refresh()
                    if (!home.available) delay(SHORTCUT_WAIT)
                }
                val kept = words.take(MAX_QUESTION)
                if (!home.ask(kept, composes = true)) unavailableFlow.value = kept
            }
        }

        internal fun unavailableShown() {
            unavailableFlow.value = null
        }

        /** The box's Ask button: the receipts answer first, else Ask ClearList opens with the words. */
        public fun askFirst(text: String) {
            viewModelScope.launch { home.askFirst(text) }
        }

        /** "Add as Item Instead" where there is no box: into [listId], which is the screen's to choose. */
        public fun add(
            text: String,
            listId: UUID,
        ) {
            addAsItem(text, listId)
        }

        /** Return in the box; true clears the field. [spoken]: the text was dictated. */
        public suspend fun submit(
            text: String,
            listId: UUID,
            spoken: Boolean = false,
        ): Boolean = home.submit(text, listId, spoken)

        internal fun addAsItem(
            text: String,
            listId: UUID,
        ) {
            viewModelScope.launch { home.addPlain(text, listId) }
        }

        /** The presses that stay on Home. The rest open another screen, which is the caller's to do. */
        internal fun press(
            press: AskCommandCard.Press,
            boxListId: UUID,
        ) {
            when (press) {
                AskCommandCard.Press.Undo -> viewModelScope.launch { home.undo() }
                is AskCommandCard.Press.Run -> viewModelScope.launch { home.run(press.outcome, boxListId) }
                is AskCommandCard.Press.Instead -> viewModelScope.launch { home.instead(press.items, press.listId) }
                AskCommandCard.Press.AddAsItem ->
                    addAsItem(
                        home.card.value
                            ?.text
                            .orEmpty(),
                        boxListId,
                    )
                AskCommandCard.Press.Dismiss -> home.dismissCard()
                is AskCommandCard.Press.MoveBooking -> viewModelScope.launch { home.move(press.itemId, press.tripId) }
                else -> Unit
            }
        }

        private fun withSession(block: suspend AskSession.() -> Unit): Job? {
            val session = home.session.value ?: return null
            return viewModelScope.launch { session.block() }
        }

        internal fun start() {
            withSession { start() }
        }

        internal fun agree() {
            withSession { agree() }
        }

        internal fun choose(id: String) {
            withSession { choose(id) }
        }

        internal fun setDraft(text: String) {
            home.session.value?.setDraft(text)
        }

        internal fun submitField() {
            stopDictating()
            withSession { submit() }
        }

        internal fun dropScope() {
            withSession { dropScope() }
        }

        internal fun followUp() {
            stopDictating()
            withSession { followUp() }
        }

        internal fun pressLocal(press: AskCommandCard.Press) {
            withSession { press(press) }
        }

        internal fun reviewSaved(
            review: AskReview,
            message: AskText,
            listId: UUID?,
        ) {
            home.session.value?.reviewSaved(review, message, listId)
        }

        internal fun closeReview() {
            home.session.value?.closeReview()
        }

        // Dictation only fills the field.

        /** The microphone: starts, or stops. The microphone permission is the screen's to ask for. */
        internal fun dictate() {
            if (voiceFlow.value.isRecording) return stopDictating()
            val session = home.session.value ?: return
            val before =
                session.state.value.draft
                    .trim()
            listen { session.setDraft(if (before.isEmpty()) it else "$before $it") }
        }

        /** The quick add's microphone: what is heard follows [before], after ", " (iOS `DictationButton`). */
        internal fun dictateQuickAdd(
            before: String,
            onText: (String) -> Unit,
        ) {
            if (voiceFlow.value.isRecording) return stopDictating()
            listen { onText(DictationText.join(before, it)) }
        }

        private fun listen(heard: (String) -> Unit) {
            val listener =
                object : SpeechRecognition.Listener {
                    override fun heard(text: String) {
                        if (hearing !== this || text.isEmpty()) return
                        heard(text)
                    }

                    override fun ended(end: SpeechRecognition.End) {
                        if (hearing !== this) return
                        hearing = null
                        voiceFlow.value =
                            AskVoice(
                                problem =
                                    when (end) {
                                        SpeechRecognition.End.FINISHED -> null
                                        SpeechRecognition.End.NOT_ALLOWED -> AskVoice.Problem.NOT_ALLOWED
                                        SpeechRecognition.End.FAILED_TO_START -> AskVoice.Problem.UNAVAILABLE
                                    },
                            )
                    }
                }
            hearing = listener
            voiceFlow.value = AskVoice(isRecording = true)
            if (!speech.start(listener)) {
                hearing = null
                voiceFlow.value = AskVoice(problem = AskVoice.Problem.UNAVAILABLE)
            }
        }

        internal fun dictationRefused() {
            voiceFlow.value = AskVoice(problem = AskVoice.Problem.NOT_ALLOWED)
        }

        internal fun stopDictating() {
            if (hearing != null) {
                hearing = null
                speech.cancel()
            }
            voiceFlow.value = AskVoice()
        }

        override fun onCleared() {
            stopDictating()
        }

        internal fun send() {
            sending = withSession { send() }
        }

        /** Stops the request. */
        internal fun cancel() {
            sending?.cancel()
        }

        internal fun retry() {
            withSession { retry() }
        }

        internal fun approve(index: Int) {
            withSession { approve(index) }
        }

        internal fun revise(
            index: Int,
            fields: List<AskEditField>,
        ) {
            withSession { revise(index, fields) }
        }

        internal fun dismissProposal(index: Int) {
            home.session.value?.dismiss(index)
        }

        internal fun undo(index: Int) {
            withSession { undo(index) }
        }

        internal fun closeSession() {
            sending?.cancel()
            stopDictating()
            home.closeSession()
        }

        private companion object {
            const val SHORTCUT_TRIES = 3
            const val SHORTCUT_WAIT = 1_000L
            const val MAX_QUESTION = 2_000
        }
    }

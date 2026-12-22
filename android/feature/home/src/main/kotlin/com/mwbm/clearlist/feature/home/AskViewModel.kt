package com.mwbm.clearlist.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ask.AskActions
import com.mwbm.clearlist.core.data.ask.AskAppliedLedger
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskHome
import com.mwbm.clearlist.core.data.ask.AskSession
import com.mwbm.clearlist.core.featureslogic.AskEditField
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** "Add or ask anything…" on V2's Home and its sheet: [AskHome] for as long as the screen's owner lives. */
@HiltViewModel
public class AskViewModel
    @Inject
    constructor(
        actions: AskActions,
        clients: AskClients,
        prefs: PreferenceStore,
        auth: AuthClient,
    ) : ViewModel() {
        internal val home = AskHome(actions, clients::current) { AskAppliedLedger(prefs, it) }
        private var sending: Job? = null

        init {
            viewModelScope.launch {
                // Another account sees nothing of the last one's cards or questions.
                auth.account.map { it.lease.scope }.distinctUntilChanged().collect {
                    sending?.cancel()
                    home.reset()
                    home.refresh()
                }
            }
        }

        public fun refresh() {
            viewModelScope.launch { home.refresh() }
        }

        /** Return in the box; true clears the field. */
        public suspend fun submit(
            text: String,
            listId: UUID,
        ): Boolean = home.submit(text, listId)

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
            home.closeSession()
        }
    }

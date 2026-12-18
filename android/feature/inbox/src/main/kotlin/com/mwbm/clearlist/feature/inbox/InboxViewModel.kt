package com.mwbm.clearlist.feature.inbox

import android.text.format.DateUtils
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.data.inbox.InboxTripChoice
import com.mwbm.clearlist.core.data.inbox.InboxTripChoices
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxOriginalError
import com.mwbm.clearlist.core.network.inbox.InboxOriginalException
import com.mwbm.clearlist.core.network.inbox.InboxOriginalFetcher
import com.mwbm.clearlist.core.network.inbox.InboxOriginalLinks
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** The Smart Inbox's retained originals: a signed link, fetched into a private file (iOS `InboxOriginalFetcher.live`). */
public class InboxOriginals(
    private val links: InboxOriginalLinks,
    private val fetcher: InboxOriginalFetcher,
) {
    public suspend fun open(importId: UUID): File = fetcher.fetch(links.originalLink(importId))

    /** Removes what a preview left. */
    public fun release(file: File) {
        file.delete()
    }

    /** Launch: nothing a closed preview left stays. */
    public fun removeAll(): Unit = fetcher.removeAll()
}

/** What Home's toolbar shows of the inbox (iOS `inboxShown`, `InboxBadge`): nothing for someone who never turned it on and has nothing in it. */
public data class InboxChrome(
    val shown: Boolean = false,
    val badge: String? = null,
    /** TalkBack's value after the icon's name ("3 need you"). */
    val value: String? = null,
)

/** The toolbar icon's state, from the smart filing switch and the store's rows. */
@HiltViewModel
public class InboxChromeViewModel
    @Inject
    constructor(
        store: InboxStore,
        settings: AppSettings,
    ) : ViewModel() {
        public val chrome: StateFlow<InboxChrome> =
            combine(InboxSmartFiling.flow(settings), store.state) { on, state ->
                InboxChrome(
                    shown = InboxSheetModel.showsToolbarButton(on, state.rows.size),
                    badge = InboxSheetModel.badge(state.unresolvedCount),
                    value = InboxSheetModel.buttonValue(state.unresolvedCount),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxChrome())
    }

/** The sheet's view model: the store's state, and what a row asks of it. */
@HiltViewModel
public class InboxViewModel
    @Inject
    constructor(
        private val store: InboxStore,
        private val applier: InboxApplier,
        private val prefs: PreferenceStore,
        private val originals: InboxOriginals,
    ) : ViewModel() {
        public val state: StateFlow<InboxStoreState> = store.state

        public val host: InboxHost =
            object : InboxHost {
                override suspend fun refresh() = store.refresh()

                override suspend fun decide(
                    action: InboxActionRow,
                    decision: InboxDecision,
                ): InboxDecisionOutcome = store.decide(action, decision)

                override suspend fun answer(
                    action: InboxActionRow,
                    choice: InboxTripChoice,
                ): InboxDecisionOutcome {
                    // Kept against the action, then confirmed: the applier reads it when the trips alone can't decide.
                    Ids.parse(action.id)?.let { InboxTripChoices(prefs).set(choice, it) }
                    return store.decide(action, InboxDecision.Confirm)
                }

                override suspend fun undo(action: InboxActionRow): InboxDecisionOutcome = store.undo(action)

                override suspend fun tripCandidates(action: InboxActionRow) = applier.tripCandidates(action)

                override suspend fun destination(action: InboxActionRow) = applier.destination(action)

                override suspend fun original(importId: String): File =
                    originals.open(Ids.parse(importId) ?: throw InboxOriginalException(InboxOriginalError.FAILED))

                override fun release(file: File) = originals.release(file)

                override fun relative(time: Instant): String =
                    DateUtils
                        .getRelativeTimeSpanString(
                            time.toEpochMilli(),
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            0,
                        ).toString()
            }
    }

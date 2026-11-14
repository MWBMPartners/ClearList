package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.GrocerySplitPrepared
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.featureslogic.BillWords
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the split sheet shows. */
@Immutable
public data class GrocerySplitState(
    /** The draft with who each matched item is for; null while the items are still being matched to people. */
    val prepared: GrocerySplitPrepared? = null,
    /** The saved bill, once Save Bill has made it: the sheet then shows its claim screen. */
    val saved: BillRef? = null,
    /** The bill the server already has for this receipt, when a save found one ("This receipt is already split."). */
    val alreadySplit: Boolean = false,
    val existing: BillRef? = null,
)

/**
 * The grocery split sheet's view model (iOS `GrocerySplitSheet`, ViewsGrocerySplitSheet.swift:235-312): reads the list's items and
 * members here and the adders from the server (only for the items the assignee rules leave open, any failure meaning none), builds the
 * draft the bill editor starts from, and remembers the bill once it is saved. One per showing of the sheet.
 */
@HiltViewModel(assistedFactory = GrocerySplitViewModel.Factory::class)
public class GrocerySplitViewModel
    @AssistedInject
    constructor(
        @Assisted private val request: GrocerySplitRequest,
        private val env: GrocerySplitEnvironment,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(request: GrocerySplitRequest): GrocerySplitViewModel
        }

        private val ui = MutableStateFlow(GrocerySplitState())
        private var started = false

        public val state: StateFlow<GrocerySplitState> = ui.asStateFlow()

        /** Builds the draft the first time the sheet opens (it needs the words "You" and "Member", which strings.xml has). */
        public fun start(words: BillWords) {
            if (started) return
            started = true
            val kind = request.kind as? GrocerySplitRequest.Kind.Split ?: return
            val list = request.target
            viewModelScope.launch {
                val me = env.myUserId
                val members = GrocerySplitFlow.members(env.members(list.id), me, env.myName, words.member)
                val candidates = GrocerySplitFlow.candidates(env.items(list))
                val prepared =
                    GrocerySplitFlow.prepare(
                        kind.receipt,
                        candidates,
                        members,
                        me,
                        env.deviceCurrency,
                        env.zone,
                        words.you,
                    ) { ids -> env.itemAdders(list.id, ids) }
                ui.update { it.copy(prepared = prepared) }
            }
        }

        /** The editor saved the bill: its claim screen follows. */
        public fun saved(ref: BillRef) {
            ui.update { it.copy(saved = ref) }
            watch(ref)
        }

        /** What [watch] is waiting on: the bill the claim screen shows now. */
        private var watching: Job? = null

        /**
         * Another phone split the receipt first: the server refused [saved], so its claim screen would only say the bill isn't there.
         * Say why, and offer the split the server kept (iOS `GrocerySplitSheet`'s `onChange(of: replacedSplit)`, the iOS review's
         * finding 2).
         */
        private fun watch(saved: BillRef) {
            val kind = request.kind as? GrocerySplitRequest.Kind.Split ?: return
            watching?.cancel()
            watching =
                viewModelScope.launch {
                    val kept = env.replacement(saved.id, kind.receipt.id, request.target).filterNotNull().first()
                    ui.update { it.copy(alreadySplit = true, existing = BillRef(kept.id, request.target.id, true)) }
                }
        }

        /** The server (or this phone) already has a bill for the receipt: offer to open it (iOS `alreadySplit`). */
        public fun alreadySplit() {
            val kind = request.kind as? GrocerySplitRequest.Kind.Split ?: return
            val existing =
                env.existingSplit(kind.receipt.id, request.target)?.let { BillRef(it.id, request.target.id, true) }
            ui.update { it.copy(alreadySplit = true, existing = existing) }
        }

        /** "Open Split": the bill already there. */
        public fun openExisting() {
            ui.update { it.copy(alreadySplit = false, saved = it.existing) }
            ui.value.saved?.let(::watch)
        }

        public fun dismissAlreadySplit() {
            ui.update { it.copy(alreadySplit = false) }
        }
    }

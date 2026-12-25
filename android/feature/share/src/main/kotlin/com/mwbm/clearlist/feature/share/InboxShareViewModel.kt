package com.mwbm.clearlist.feature.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxReadsBlocks
import com.mwbm.clearlist.core.data.inbox.InboxShareCapture
import com.mwbm.clearlist.core.data.inbox.InboxShareInput
import com.mwbm.clearlist.core.data.inbox.InboxShareReport
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** What the smart-filing share sheet shows: confirm first, then save (iOS `SmartInboxShareModel.Phase` after the tap). */
public enum class InboxSharePhase { CONFIRM, SAVING, SAVED, SAVED_WITH_PROBLEMS, FAILED, OFF }

/** Why nothing was saved (iOS `SmartInboxShareModel.finish`'s three messages). */
public enum class InboxShareFailure { TOO_LARGE, UNSUPPORTED, GENERIC }

public data class InboxShareState(
    val phase: InboxSharePhase = InboxSharePhase.CONFIRM,
    /** Set with [InboxSharePhase.FAILED]. */
    val failure: InboxShareFailure? = null,
    /** What was saved and what wasn't, once the capture is done. */
    val report: InboxShareReport? = null,
    /** The confirmation has been shown: the activity finishes. */
    val finished: Boolean = false,
    /** Bound to the share this sheet is showing. Confirm must name the same id. */
    val offerId: Long = 0,
    /** How many items the share carries, shown on the confirm sheet. */
    val itemCount: Int = 0,
    /** A sanitised preview of the share, or null when nothing safe can be shown. */
    val preview: String? = null,
) {
    val savedCount: Int get() = report?.savedCount ?: 0
}

/**
 * The share target with smart filing on: the sheet first asks to save, and only an explicit tap of
 * [confirm] writes the outbox and asks for the upload. Cancel, Back and dismiss write nothing. A problem
 * with some items keeps the sheet until Done. With smart filing off nothing is saved: an image-only share
 * gets the "Smart Filing Is Off" notice ([showOff]); text, links and one PDF take today's flows.
 */
@HiltViewModel
public class InboxShareViewModel
    @Inject
    constructor(
        private val outbox: InboxOutbox,
        private val settings: AppSettings,
        private val auth: AuthClient,
        private val upload: InboxUploadTrigger,
        private val sidecars: InboxSidecarReader,
        private val v2: V2Switch,
    ) : ViewModel() {
        private val mutable = MutableStateFlow(InboxShareState())
        public val state: StateFlow<InboxShareState> = mutable.asStateFlow()
        private var offered = false
        private var confirmed = false
        private var cancelled = false
        private var saving = false
        private var pending: List<InboxShareInput> = emptyList()
        private var offerId: Long = 0
        private var nextOfferId: Long = 0
        private var offeredScope: String? = null

        /** How long "Saved on Device" shows when all went well (iOS 1.2 s). */
        internal var confirmationTime: Duration = 1200.milliseconds
        internal var io: CoroutineDispatcher = Dispatchers.IO

        /** Smart filing is on and someone is signed in (iOS: the switch, and an active account scope). */
        public fun takesShare(): Boolean = InboxSmartFiling.isEnabled(settings) && auth.isAuthenticated

        /** Images and screenshots can only be saved with smart filing on. */
        public fun showOff() {
            if (offered) return
            offered = true
            mutable.value = InboxShareState(InboxSharePhase.OFF)
        }

        /**
         * Holds [inputs] for the confirm sheet. Writes nothing and queues no upload. Runs once, whatever the
         * activity does meanwhile (rotation).
         */
        public fun offer(inputs: List<InboxShareInput>) {
            if (offered) return
            offered = true
            pending = inputs
            nextOfferId += 1
            offerId = nextOfferId
            offeredScope = auth.accountScope
            mutable.value =
                InboxShareState(
                    phase = InboxSharePhase.CONFIRM,
                    offerId = offerId,
                    itemCount = inputs.size,
                    preview = SharePreview.of(inputs),
                )
        }

        /**
         * Saves the offered share after the person taps Save. [offerId] must be the id the sheet is showing.
         * A second tap, a stale id, or a tap after cancel writes nothing more.
         */
        public fun confirm(offerId: Long) {
            if (!offered || cancelled || confirmed) return
            if (offerId != this.offerId) return
            if (mutable.value.phase != InboxSharePhase.CONFIRM) return
            if (!auth.isAuthenticated || auth.accountScope != offeredScope || !InboxSmartFiling.isEnabled(settings)) {
                cancel()
                return
            }
            confirmed = true
            start(pending)
        }

        /** Cancel, Back or dismiss: nothing is written and no upload is queued. */
        public fun cancel() {
            if (confirmed || cancelled) return
            cancelled = true
            pending = emptyList()
            mutable.value = InboxShareState(phase = InboxSharePhase.CONFIRM, finished = true, offerId = offerId)
        }

        /** Saves [inputs] to the signed-in account's outbox. Runs once, after [confirm]. */
        private fun start(inputs: List<InboxShareInput>) {
            if (!confirmed || saving) return
            val scope = offeredScope ?: return
            saving = true
            mutable.value = mutable.value.copy(phase = InboxSharePhase.SAVING, finished = false)
            viewModelScope.launch {
                val report =
                    try {
                        InboxShareCapture(
                            outbox,
                            scope,
                            io = io,
                            sidecars = sidecars,
                            readCodes = v2.isOn,
                            readBlocks = InboxReadsBlocks.isOn(settings),
                        ).capture(inputs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        InboxShareReport(failed = 1)
                    }
                if (report.savedCount > 0) {
                    // Sends as soon as there is a network; a device with no key yet sends once the app registers one.
                    // The items are safe in the outbox either way, so a scheduler that can't be reached doesn't stop the confirmation.
                    // Asked before the state changes, so whoever sees "saved" can count on the upload having been asked for.
                    runCatching { upload.kick() }
                }
                finish(report)
                if (report.savedCount > 0) {
                    // Brief confirmation; a problem with some items stays until dismissed.
                    if (!report.hasProblems) {
                        withContext(io) { delay(confirmationTime) }
                        mutable.update { it.copy(finished = true) }
                    }
                }
            }
        }

        private fun finish(report: InboxShareReport) {
            mutable.value =
                when {
                    report.savedCount == 0 ->
                        InboxShareState(
                            InboxSharePhase.FAILED,
                            failure =
                                when {
                                    report.tooLarge > 0 -> InboxShareFailure.TOO_LARGE
                                    report.unsupported > 0 -> InboxShareFailure.UNSUPPORTED
                                    else -> InboxShareFailure.GENERIC
                                },
                            report = report,
                            offerId = offerId,
                        )
                    report.hasProblems ->
                        InboxShareState(InboxSharePhase.SAVED_WITH_PROBLEMS, report = report, offerId = offerId)
                    else -> InboxShareState(InboxSharePhase.SAVED, report = report, offerId = offerId)
                }
        }
    }

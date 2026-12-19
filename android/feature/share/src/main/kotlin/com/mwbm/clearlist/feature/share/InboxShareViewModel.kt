package com.mwbm.clearlist.feature.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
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

/** What the smart-filing share sheet shows while and after it saves (iOS `SmartInboxShareModel.Phase`). */
public enum class InboxSharePhase { SAVING, SAVED, SAVED_WITH_PROBLEMS, FAILED, OFF }

/** Why nothing was saved (iOS `SmartInboxShareModel.finish`'s three messages). */
public enum class InboxShareFailure { TOO_LARGE, UNSUPPORTED, GENERIC }

public data class InboxShareState(
    val phase: InboxSharePhase = InboxSharePhase.SAVING,
    /** Set with [InboxSharePhase.FAILED]. */
    val failure: InboxShareFailure? = null,
    /** What was saved and what wasn't, once the capture is done. */
    val report: InboxShareReport? = null,
    /** The confirmation has been shown: the activity finishes. */
    val finished: Boolean = false,
) {
    val savedCount: Int get() = report?.savedCount ?: 0
}

/**
 * The share target with smart filing on (iOS `ShareViewController.runSmartInbox` and `SmartInboxShareModel`): every item the share
 * carries is saved to the outbox (streamed, bounded), the upload is asked for, "Saved on Device" shows briefly, and the sheet
 * finishes with no prompt. A problem with some items keeps the sheet until Done. With smart filing off nothing is saved: an
 * image-only share gets the "Smart Filing Is Off" notice ([showOff]); text, links and one PDF take today's flows.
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
    ) : ViewModel() {
        private val mutable = MutableStateFlow(InboxShareState())
        public val state: StateFlow<InboxShareState> = mutable.asStateFlow()
        private var started = false

        /** How long "Saved on Device" shows when all went well (iOS 1.2 s). */
        internal var confirmationTime: Duration = 1200.milliseconds
        internal var io: CoroutineDispatcher = Dispatchers.IO

        /** Smart filing is on and someone is signed in (iOS: the switch, and an active account scope). */
        public fun takesShare(): Boolean = InboxSmartFiling.isEnabled(settings) && auth.isAuthenticated

        /** Images and screenshots can only be saved with smart filing on. */
        public fun showOff() {
            if (started) return
            started = true
            mutable.value = InboxShareState(InboxSharePhase.OFF)
        }

        /** Saves [inputs] to the signed-in account's outbox. Runs once, whatever the activity does meanwhile (rotation). */
        public fun start(inputs: List<InboxShareInput>) {
            if (started) return
            started = true
            val scope = auth.accountScope
            viewModelScope.launch {
                val report =
                    try {
                        InboxShareCapture(outbox, scope, io = io, sidecars = sidecars).capture(inputs)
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
                    // Brief confirmation, no prompt; a problem with some items stays until dismissed.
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
                        )
                    report.hasProblems -> InboxShareState(InboxSharePhase.SAVED_WITH_PROBLEMS, report = report)
                    else -> InboxShareState(InboxSharePhase.SAVED, report = report)
                }
        }
    }

package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxAppCapture
import com.mwbm.clearlist.core.data.inbox.InboxAppFile
import com.mwbm.clearlist.core.data.inbox.InboxAppResult
import com.mwbm.clearlist.core.data.inbox.InboxShareReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** What the capture line under the sheet's bar says (iOS `InboxCaptureModel.State`). */
public sealed interface InboxCaptureState {
    public data object Idle : InboxCaptureState

    public data object Saving : InboxCaptureState

    public data class Done(
        val message: String,
    ) : InboxCaptureState
}

/** What copying a picker's choices made: the files, the temporary copies to remove after, and what was turned away on the way. */
public class InboxPickedCopy(
    public val items: List<InboxAppFile> = emptyList(),
    public val temporaries: List<File> = emptyList(),
    public val tooLarge: Int = 0,
    public val failed: Int = 0,
)

/**
 * The in-app capture's busy state and its save (iOS `InboxCaptureModel`, ViewsInboxCapture.swift). One capture runs at a time: while
 * one does, or while the picker's files are still being copied ([beginLoading]), another is refused, and the temporary copies it
 * brought are removed at once. Whatever happens, a capture's copies are removed when it is done with them.
 */
public class InboxCaptureModel(
    private val scope: CoroutineScope,
    /** A fresh capture for the signed-in account, made when a save runs (the account and the switch are read then). */
    private val capture: () -> InboxAppCapture,
    /** Asks for the outbox to be sent, once something was saved. */
    private val afterSave: () -> Unit = {},
    initial: InboxCaptureState = InboxCaptureState.Idle,
) {
    private val mutable = MutableStateFlow(initial)
    public val state: StateFlow<InboxCaptureState> = mutable.asStateFlow()
    private var job: Job? = null

    /** The picker's files are still being copied: a second Add waits, and the files that follow are this capture's own. */
    private var loading = false

    public val isSaving: Boolean get() = mutable.value == InboxCaptureState.Saving

    public fun cancel() {
        job?.cancel()
    }

    /**
     * Marks the capture busy while the picker's files are copied, so a second Add can't start meanwhile and have its files dropped.
     * False when a capture is already under way (nothing was copied yet, so nothing is left behind).
     */
    public fun beginLoading(): Boolean {
        if (isSaving) return false
        mutable.value = InboxCaptureState.Saving
        loading = true
        return true
    }

    /**
     * An Add whose files must first be copied from the picker's content (a Files or Photos choice, a camera page): busy from now
     * until the copies are made and saved. Refused (nothing is copied) while a capture is under way. Runs in the model's scope, so
     * leaving the sheet doesn't strand the "Saving" line.
     */
    public fun load(copy: suspend () -> InboxPickedCopy) {
        if (!beginLoading()) return
        job =
            scope.launch {
                val copied =
                    try {
                        copy()
                    } catch (e: CancellationException) {
                        loading = false
                        mutable.value = InboxCaptureState.Idle
                        throw e
                    } catch (_: Exception) {
                        InboxPickedCopy(failed = 1)
                    }
                save(copied.items, copied.temporaries, copied.tooLarge, copied.failed)
            }
    }

    /**
     * Saves [items], then removes [cleanup] (temporary copies) and asks for the upload. A save refused because another is running
     * removes its copies at once. [tooLarge] and [failed] count what the caller already turned away.
     */
    public fun save(
        items: List<InboxAppFile>,
        cleanup: List<File> = emptyList(),
        tooLarge: Int = 0,
        failed: Int = 0,
    ) {
        if (isSaving && !loading) {
            release(cleanup)
            return
        }
        loading = false
        mutable.value = InboxCaptureState.Saving
        val capture = capture()
        job =
            scope.launch {
                val result =
                    try {
                        capture.save(items).plus(tooLarge, failed)
                    } catch (e: CancellationException) {
                        mutable.value = InboxCaptureState.Idle
                        throw e
                    } catch (_: Exception) {
                        InboxAppResult(InboxShareReport(failed = 1)).plus(tooLarge, failed)
                    } finally {
                        release(cleanup)
                    }
                if (result.savedCount > 0) afterSave()
                mutable.value = InboxCaptureState.Done(result.message)
            }
    }

    /** Saves pasted words or a web address (V2; iOS `savePasted`). Refused while a capture runs. */
    public fun savePasted(text: String) {
        if (isSaving) return
        mutable.value = InboxCaptureState.Saving
        val capture = capture()
        job =
            scope.launch {
                val result =
                    try {
                        capture.savePasted(text)
                    } catch (e: CancellationException) {
                        mutable.value = InboxCaptureState.Idle
                        throw e
                    } catch (_: Exception) {
                        InboxAppResult(InboxShareReport(failed = 1))
                    }
                if (result.savedCount > 0) afterSave()
                mutable.value = InboxCaptureState.Done(result.message)
            }
    }

    /** Says why nothing was captured. */
    public fun report(message: String) {
        if (!isSaving) mutable.value = InboxCaptureState.Done(message)
    }

    /** Takes the confirmation away. */
    public fun dismissStatus() {
        if (!isSaving) mutable.value = InboxCaptureState.Idle
    }

    public companion object {
        /** Lets go of what a capture that won't run was holding: the temporary copies. */
        public fun release(cleanup: List<File>) {
            for (file in cleanup) file.delete()
        }
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * "What should others call you?", asked once per account before the user first shares a list or joins one, when
 * their profile has no display name (iOS `displayNamePrompt(before:)` and `DisplayNamePromptSheet`,
 * ViewsComponentsDisplayNamePrompt.swift). Each action waits for the prompt when [DisplayNamePrompt] says it's
 * needed, else runs at once; Save and Cancel both let it go ahead. An unreadable profile asks nothing: "no name" is
 * never assumed from a failed request. Shared lists show the name under each item the user adds; Settings remains the
 * place to change it.
 *
 * One per place that asks (the app for joins, each share sheet for sharing), as iOS attaches the modifier to each;
 * the asked flag is the account's, so a second place never asks again. Confine it to the main thread.
 */
public class DisplayNamePrompter(
    private val auth: AuthClient,
    private val engine: SharedListSyncEngine,
    private val prefs: PreferenceStore,
    private val scope: CoroutineScope,
) : DisplayNameGate {
    /** The prompt on show: its [prefill] (the name the identity provider shared, or nothing), and how saving went. */
    public data class Prompt(
        val id: Long,
        val prefill: String,
        val isSaving: Boolean = false,
        /** Why the last Save failed, as iOS words it; cleared by the next edit or Save. */
        val error: String? = null,
        /** Saved: the sheet slides away, then calls [dismissed]. */
        val isSaved: Boolean = false,
    )

    private val shown = MutableStateFlow<Prompt?>(null)

    /** The prompt to show, until [dismissed]. */
    public val prompt: StateFlow<Prompt?> get() = shown.asStateFlow()

    /** The latest request: a newer one (a second tap) replaces one whose profile read is still under way. */
    private var latestRequest = 0L
    private var promptCount = 0L

    /** Completes once the prompt on show goes away, letting its action run. */
    private var closed: CompletableDeferred<Unit>? = null

    /** Runs [action] once the prompt, if one is needed, has gone (iOS `NameGatedAction`). */
    public fun request(action: () -> Unit) {
        val ticket = ++latestRequest
        scope.launch { if (awaitPrompt(ticket)) action() }
    }

    override suspend fun beforeJoining(join: suspend () -> Unit) {
        val ticket = ++latestRequest
        if (awaitPrompt(ticket)) join()
    }

    /**
     * Asks for a name when one is needed and waits until the prompt goes. False when a newer request replaced this
     * one while the profile was being read (iOS's `.task(id:)` restarting).
     */
    private suspend fun awaitPrompt(ticket: Long): Boolean {
        val prefill = prefillIfNeeded()
        if (ticket != latestRequest) return false
        if (prefill == null) return true
        auth.currentUserId?.let { DisplayNamePrompt.markAsked(prefs, it) }
        val done = CompletableDeferred<Unit>()
        // Only one prompt at a time; asked is now recorded, so no later request shows another.
        closed?.complete(Unit)
        closed = done
        shown.value = Prompt(++promptCount, ServerBounds.text(prefill, DisplayNames.MAX_LENGTH))
        done.await()
        return true
    }

    /** The text to prefill when the prompt should be shown now, else null (iOS `prefillIfNeeded`). */
    public suspend fun prefillIfNeeded(): String? {
        val userId = auth.currentUserId ?: return null
        if (DisplayNamePrompt.wasAsked(prefs, userId)) return null
        val name =
            try {
                engine.fetchMyDisplayName()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
        if (auth.currentUserId != userId) return null
        if (!DisplayNamePrompt.isNeeded(auth.isAuthenticated, name, DisplayNamePrompt.wasAsked(prefs, userId))) return null
        return auth.providedName ?: ""
    }

    /** The field changed: an error from the last Save goes (iOS `onChange(of: name)`). */
    public fun edited() {
        shown.value?.let { if (it.error != null) shown.value = it.copy(error = null) }
    }

    /**
     * Save: the trimmed name goes to the profile and every membership; once saved the prompt closes. A blank name, or
     * one while saving, does nothing; a refusal stays on the prompt as its error.
     */
    public fun save(name: String) {
        val current = shown.value ?: return
        if (name.isBlank() || current.isSaving || current.isSaved) return
        shown.value = current.copy(isSaving = true, error = null)
        scope.launch {
            val error =
                try {
                    engine.setDisplayName(name)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    NetworkErrorText.of(e)
                } catch (e: Exception) {
                    e.message.orEmpty()
                }
            val now = shown.value?.takeIf { it.id == current.id } ?: return@launch
            shown.value = if (error == null) now.copy(isSaving = false, isSaved = true) else now.copy(isSaving = false, error = error)
        }
    }

    /** The prompt has gone, however it was dismissed (Cancel, Save, a drag, Back): the waiting action runs. */
    public fun dismissed() {
        if (shown.value?.isSaving == true) return
        shown.value = null
        closed?.complete(Unit)
        closed = null
    }
}

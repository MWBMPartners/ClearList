package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.TripBookings
import com.mwbm.clearlist.core.featureslogic.AgreedPattern
import com.mwbm.clearlist.core.featureslogic.BookingChange
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.CancelBy
import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.CivilDate
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearning
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.FilingPattern
import com.mwbm.clearlist.core.featureslogic.FilingPatterns
import com.mwbm.clearlist.core.featureslogic.InboxBooking
import com.mwbm.clearlist.core.featureslogic.InboxLearnedCard
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemIconLibrary
import com.mwbm.clearlist.core.featureslogic.ThingKinds
import com.mwbm.clearlist.core.featureslogic.TripHubFacts
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.inbox.InboxActionReply
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy
import com.mwbm.clearlist.core.network.inbox.InboxImportRow
import com.mwbm.clearlist.core.network.inbox.InboxStateReply
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.UniversalColumns
import com.mwbm.clearlist.core.sync.string
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/*
 * The Smart Inbox as the device sees it (iOS `InboxStore`, ServicesInboxStore.swift; the review sheet binds to this). One store,
 * per signed-in account:
 *
 * - POLL. [InboxStore.refresh] calls `inbox_state` with the opaque cursor and calls again straight away while `more` is true.
 *   Rows can repeat, so imports and actions are upserted by id. The cursor and the rows are cached per account
 *   (`<cache>/inbox/<scope>.json`), so a relaunch starts from where it stopped. Triggers: the app coming to the foreground
 *   ([InboxStore.foreground]), after an upload ([InboxStore.afterUpload]), and on demand.
 * - RECONCILE. Each outbox item that has an import (the id recorded at upload, else its `item_id`) takes that import's status; an
 *   import that was dismissed, undone or merged as a duplicate drops its outbox item.
 * - APPLY. Approved actions go to [InboxApplier]; an undone one is compensated by fingerprint. Replies update the held rows.
 * - DECIDE. [InboxStore.decide] sends the version the person saw. A `stale_version` refusal fetches the state again and answers
 *   [InboxDecisionOutcome.Stale]; nothing is retried blind. [InboxStore.dismiss] clears a whole capture that has nothing to decide.
 * - ACCOUNT. Everything is keyed by the account scope. A reply that comes back after the account changed is dropped, and another
 *   account's rows never reach the applier.
 *
 * Use from one thread (the main thread, as the repositories it drives): the state it holds is not locked.
 * Logs hold no text bodies, names or URLs; only counts and codes.
 */

/** What a person decides about a proposed action. */
public sealed interface InboxDecision {
    public data object Confirm : InboxDecision

    public data class Correct(
        val payload: JsonElement,
    ) : InboxDecision

    public data object Dismiss : InboxDecision

    /** A booking's changes were gone through one at a time, and the accepted ones are made: closed, not turned down. */
    public data object Reviewed : InboxDecision
}

/** How a `decide` or `undo` ended. */
public sealed interface InboxDecisionOutcome {
    /** The server accepted it; the action as it now stands. */
    public data class Done(
        val action: InboxActionRow,
    ) : InboxDecisionOutcome

    /** A whole capture was dismissed ([InboxStore.dismiss]): it had no action, so there is none to answer with. */
    public data object Dismissed : InboxDecisionOutcome

    /** The action had moved (another device, the worker): the state was fetched again, so the rows are current. */
    public data object Stale : InboxDecisionOutcome

    /** Another device holds the apply lease (an undo meanwhile is refused until it finishes). */
    public data object Busy : InboxDecisionOutcome

    public data class Failed(
        val error: InboxApiError,
    ) : InboxDecisionOutcome
}

/** One line of the inbox: a server import with its live actions, or an item still on this device. */
public data class InboxRow(
    /** The import id, or the outbox item id for an item the server hasn't confirmed (lower case). */
    val id: String,
    val importId: String? = null,
    /** The outbox item (`item_id`) behind this row on this device, if any. */
    val outboxItemId: String? = null,
    val kind: String? = null,
    val channel: String? = null,
    /** The server's status word (`ready`, `duplicate`, `dismissed`, `undone`... included). */
    val serverStatus: String? = null,
    /**
     * The device status: null for the server statuses with no row of their own (`ready`, `duplicate`, `dismissed`, `undone`).
     * `ready` reads as being filed.
     */
    val status: InboxStatus? = null,
    val title: String? = null,
    val url: String? = null,
    val textPreview: String? = null,
    val capturedAt: String? = null,
    val lastError: String? = null,
    /** `{attachment_id, mime, byte_size, page_count}` while the server still keeps the original document. */
    val original: JsonObject? = null,
    /** The live (not superseded) actions, in order. */
    val actions: List<InboxActionRow> = emptyList(),
    /** What `inbox_state_v2` said about the item (API_CONTRACT §15.1). */
    val details: JsonElement? = null,
    /** Where the capture was started (§19.4): puts that list first, and never gives access. */
    val originId: String? = null,
    /** When the server says everything here was decided. */
    val resolvedAt: String? = null,
) {
    val isLocalOnly: Boolean get() = importId == null

    /** Counts toward the toolbar number. */
    val isUnresolved: Boolean get() = status?.isUnresolved ?: false

    /**
     * Something here waits for the person (a proposal to confirm, correct or dismiss). A typed draft held for later is never a
     * proposal: nothing to confirm.
     */
    val hasProposal: Boolean get() = actions.any { it.state == "proposed" && !InboxActionKind.isTypedDraft(it.kind) }

    /**
     * It waits for the person and has no open action to decide or undo, so the capture itself is what they dismiss. By status and
     * action state only, never by why nothing was proposed. The states are the ones `inbox_dismiss_import` refuses.
     */
    val canDismiss: Boolean get() =
        isUnresolved && actions.none { it.state in setOf("proposed", "approved", "applying", "applied") }
}

/** Where something just filed went: the person's own list or trip, or one of the app's pages. */
public sealed interface InboxFiledPlace {
    public data class Named(
        val name: String,
    ) : InboxFiledPlace

    public data object Receipts : InboxFiledPlace

    public data object Recipes : InboxFiledPlace

    public data object Bills : InboxFiledPlace
}

/** What became of Undo on the notice. */
public sealed interface InboxFiledNote {
    public data object Undone : InboxFiledNote

    public data class Kept(
        val count: Int,
    ) : InboxFiledNote

    public data class Failed(
        val outcome: InboxDecisionOutcome,
    ) : InboxFiledNote

    /** Accepted details that the item no longer held as they were shown. */
    public data object ValuesChanged : InboxFiledNote
}

/** ClearList V2: something just filed, for "Added to … · Undo" on whichever screen the person is on. */
public data class InboxFiledNotice(
    val actionId: String,
    val place: InboxFiledPlace,
    /** Goes up with each new thing to say. */
    val serial: Int,
    /** Offered only while the server would take it. */
    val canUndo: Boolean,
    val note: InboxFiledNote? = null,
    /** What the Undo did in the calendar, said after [note]. */
    val calendar: List<InboxCalendarUndo> = emptyList(),
)

/** A confirmation about a booking already on a trip, for the Booking Changes sheet. Nothing is written by asking. */
public data class InboxBookingRequest(
    val rootId: UUID,
    val itemId: UUID,
    val captured: BookingFacts,
    /** Seconds since 1970. */
    val sentAt: Long?,
    /** What the last message said, when the inbox filed it; null reads what this device kept. */
    val said: BookingSaid?,
    val cancels: Boolean,
    val zoneAssumed: Boolean,
)

/** The answers given to an inbox action's parts, and where the next one goes. */
public class InboxBookingAnswering(
    public val answers: () -> Map<String, Boolean>,
    public val record: (part: String, accepted: Boolean) -> Unit,
)

/** Where a confirmation about a booking already on a trip stands, and the sheet for its next part. */
public data class InboxBookingReview(
    val review: InboxBooking.Review,
    val request: InboxBookingRequest?,
)

/** What the screens read. */
public data class InboxStoreState(
    /** The inbox, newest first. Includes items still on this device ([InboxRow.isLocalOnly]). */
    val rows: List<InboxRow> = emptyList(),
    /** The toolbar number: what needs the person (the server's `unresolved`, plus items that failed before reaching it). */
    val unresolvedCount: Int = 0,
    val isRefreshing: Boolean = false,
    val lastError: InboxApiError? = null,
    /** Records an undo kept because they were edited since ("You've changed this since; it was kept"), by action id. */
    val keptByUndo: Map<String, List<UUID>> = emptyMap(),
    /** Recipe suggestions as applied on this device, by action id: on a list or not. */
    val suggestionsByAction: Map<String, List<InboxSuggestedItem>> = emptyMap(),
    /** Whether this person can choose where items are saved now: ClearList V2 is on here and the server says so (§15). */
    val canChoose: Boolean = false,
    /** The server reads any kind of capture for this person (§19.4): only then is an origin sent. */
    val universal: Boolean = false,
    /** The level set for each item type (§15.5); empty until read, or where choosing is off. */
    val levels: Map<String, String> = emptyMap(),
    /** Moves whenever what was learned changes, so a suggestion or card already on screen is worked out again. */
    val learningRevision: Int = 0,
    /** What was just filed (V2); null once dismissed. */
    val filed: InboxFiledNotice? = null,
    /** The inbox sheet covers the app, so it shows the notice itself and the app's copy waits. */
    val sheetOpen: Boolean = false,
    /** What an Undo did in the calendar, by action id in lower case. */
    val calendarNotes: Map<String, List<InboxCalendarUndo>> = emptyMap(),
    val calendarAsk: InboxCalendarAsk? = null,
    /** What ClearList could file by itself, once the person's own filing has shown it ([FilingPatterns]). */
    val offer: FilingOffer? = null,
)

/** Why a choice wasn't made or filed (the screen words it). */
public sealed interface InboxChoiceProblem {
    /** The place can't take it: a reason of `inbox_release`. */
    public data class AskedAgain(
        val reason: String,
    ) : InboxChoiceProblem

    /** Choosing is off for this person just now. */
    public data object Unavailable : InboxChoiceProblem

    public data object Busy : InboxChoiceProblem

    public data object Stale : InboxChoiceProblem

    /** The item no longer holds what the person was shown (§19.6). */
    public data object StaleDetails : InboxChoiceProblem

    public data class Failed(
        val error: InboxApiError,
    ) : InboxChoiceProblem
}

/** How a choice ended: filed, with the calendar entries still to be shown to the person, or why not. */
public sealed interface InboxChoiceOutcome {
    public data class Done(
        val calendar: List<CalendarDraft> = emptyList(),
    ) : InboxChoiceOutcome

    public data class Refused(
        val problem: InboxChoiceProblem,
    ) : InboxChoiceOutcome
}

public class InboxStore(
    public val api: InboxApi,
    private val scopeProvider: () -> String,
    public val applier: InboxApplier,
    private val outbox: () -> InboxOutbox? = { null },
    private val cacheDirectory: File,
    private val prefs: PreferenceStore,
    private val keys: InboxCaptureKeyManager? = null,
    private val pageSize: Int = 100,
    /** Sends what the outbox holds (the uploader's `drain`, or a request for the upload worker). */
    private val drain: suspend (scope: String) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Turns this device's smart-filing switch off (P1-M2, iOS `forget(scope:keepSwitch:)`): the next account starts with it off. */
    private val clearSmartFiling: suspend () -> Unit = {},
    /** Stops an account's uploads in flight (P1-L3, iOS `cancelUploads`: the uploader's `cancelAll`). */
    private val cancelUploads: suspend (scope: String) -> Unit = {},
    /** ClearList V2 is on here; off, the store calls the server exactly as V1 does. */
    private val destinations: () -> Boolean = { false },
    /** Hears whether the server reads any kind of capture for this account, whenever it says ([InboxReadsBlocks]). */
    private val noteUniversal: suspend (Boolean) -> Unit = {},
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** What was added to the phone's calendar, which Undo takes back (ARCHITECTURE A9). */
    private val calendar: InboxCalendarAdditions? = null,
    /** kinds.txt, for what a thing is (`ThingKinds`). */
    private val kinds: () -> ThingKinds = { NO_KINDS },
) : InboxStateForgetter {
    private val mutable = MutableStateFlow(InboxStoreState())

    /** What the toolbar icon, the badge and the sheet read. */
    public val state: StateFlow<InboxStoreState> = mutable.asStateFlow()

    public val rows: List<InboxRow> get() = mutable.value.rows
    public val unresolvedCount: Int get() = mutable.value.unresolvedCount
    public val keptByUndo: Map<String, List<UUID>> get() = mutable.value.keptByUndo
    public val lastError: InboxApiError? get() = mutable.value.lastError

    private var scope = ClearList.GUEST_SCOPE
    private var cursor: String? = null
    private val imports = LinkedHashMap<String, InboxImportRow>()
    private val actions = LinkedHashMap<String, InboxActionRow>()
    private var serverUnresolved = 0
    private var flight: Job? = null
    private var refreshAgain = false

    /** What a refresh saved by itself, or tried to: not tried again until the app is next launched. */
    private val selfTried = HashSet<String>()

    /** What the offer was worked out from: it takes a moment, so only again when this changes. */
    private var offeredFrom: List<String>? = null

    /** The server has no `inbox_state_v2`: the older calls until the account changes or the app is next launched. */
    private var v2Missing = false

    /** The call the cached rows and cursor came from: 1 or 2. */
    private var contract = 1

    /** Choices being made or filed now, so a second tap or a refresh leaves them alone. */
    private val inFlight = HashSet<String>()

    init {
        applier.bookingStamp = ::bookingStamp
        applier.codeLinks = { outbox()?.codeLinks(scopeProvider()).orEmpty() }
        applier.keepsSameReference = ::isNarrowed
    }

    // MARK: Lifecycle

    /**
     * The app is in front: register a key if none is stored or the server refused it, send what the outbox holds, and read the
     * state. The upload worker calls [afterUpload] once it has sent something (they may have been received).
     * With [smartFilingOn] false (iOS `foregroundIfEnabled`: someone who never turned it on sees no new network use) the key
     * and the state are left alone and only what the outbox holds is sent.
     */
    public suspend fun foreground(
        scope: String? = null,
        smartFilingOn: Boolean = true,
    ) {
        val account = scope ?: scopeProvider()
        if (account == ClearList.GUEST_SCOPE) {
            activate(ClearList.GUEST_SCOPE)
            return
        }
        activate(account)
        if (!smartFilingOn) {
            drain(account)
            return
        }
        keys?.ensureRegistered(account)
        refresh()
        drain(account)
    }

    /** Reads the state after an upload finished. */
    public suspend fun afterUpload(): Unit = refresh()

    /**
     * Before sign-out, while the session is still valid: revokes this device's capture key and drops the account's cached rows and
     * pending acknowledgements. Local records the inbox created stay (they are the person's own).
     */
    public suspend fun willSignOut() {
        val account = if (scope == ClearList.GUEST_SCOPE) scopeProvider() else scope
        keys?.revoke(account)
        forget(account)
    }

    /**
     * Before "Delete Smart Inbox Data" calls the server (iOS `stopCurrentUploads`): stops the signed-in account's sends in flight, so
     * none lands after the delete and recreates what it removed (P1-L3).
     */
    public suspend fun stopCurrentUploads() {
        val account = if (scope == ClearList.GUEST_SCOPE) scopeProvider() else scope
        if (account == ClearList.GUEST_SCOPE) return
        cancelUploads(account)
    }

    /** Consent withdrawn: the calendar events kept for Undo go, with their copies (ARCHITECTURE A9). */
    public fun forgetCalendarAdditions() {
        InboxCalendarAdditions.removeAll(scopeProvider(), prefs)
        mutable.update { it.copy(calendarNotes = emptyMap(), calendarAsk = null) }
    }

    /**
     * After "Delete Smart Inbox Data" succeeded on the server (iOS `forgetCurrentAccount`): forgets the signed-in account's inbox data on
     * this device. Local only; nothing happens for a guest.
     */
    public suspend fun forgetCurrentAccount() {
        val account = if (scope == ClearList.GUEST_SCOPE) scopeProvider() else scope
        if (account == ClearList.GUEST_SCOPE) return
        forget(account, keepSwitch = true)
    }

    /**
     * Sign-out (normal or forced), account deletion or an account switch: nothing of [scope] stays in memory, in the cache, in the
     * outbox (shared documents waiting to send) or in the key store (the capture key). Local only, no network, safe to call twice.
     * The records the inbox filed stay: they are the person's own.
     */
    override suspend fun forget(scope: String): Unit = forget(scope, keepSwitch = false)

    /**
     * [forget], and (unless [keepSwitch]) the device's smart-filing switch goes off: it is the signed-in account's opt-in, and it comes
     * back only from the account's own settings or its own toggle. Deleting Smart Inbox Data keeps it: the account stays signed in.
     */
    public suspend fun forget(
        scope: String,
        keepSwitch: Boolean,
    ) {
        if (!keepSwitch) clearSmartFiling()
        // A send already in flight must not land after this (P1-L3): stop this account's uploads and their body files.
        cancelUploads(scope)
        withContext(io) {
            runCatching { cacheFile(scope).delete() }
            runCatching { outbox()?.removeAccountData(scope) }.onFailure { if (it !is IOException) throw it }
        }
        InboxLearningStore.removeAll(scope, prefs)
        removeAccountNotes(scope, prefs)
        keys?.forget(scope)
        if (this.scope == scope) activate(ClearList.GUEST_SCOPE)
    }

    /** Makes [account] the one the store shows; the previous account's rows leave memory. */
    private suspend fun activate(account: String) {
        if (account == scope) return
        scope = account
        cursor = null
        imports.clear()
        actions.clear()
        serverUnresolved = 0
        v2Missing = false
        contract = 1
        inFlight.clear()
        selfTried.clear()
        offeredFrom = null
        mutable.update {
            it.copy(
                keptByUndo = emptyMap(),
                calendarNotes = emptyMap(),
                calendarAsk = null,
                suggestionsByAction = emptyMap(),
                lastError = null,
                canChoose = false,
                universal = false,
                levels = emptyMap(),
                filed = null,
                offer = null,
            )
        }
        if (account != ClearList.GUEST_SCOPE) loadCache()
        rebuild()
    }

    // MARK: Refresh

    /**
     * Reads every page of the state, reconciles the outbox, applies what is approved, and rebuilds the rows. Calls that arrive
     * while one is running are folded into one more pass.
     */
    public suspend fun refresh() {
        // A refresh asked for by what a refresh runs would wait for itself.
        if (currentCoroutineContext()[InRefreshKey] != null) return
        val running = flight
        if (running != null) {
            refreshAgain = true
            running.join()
            return
        }
        coroutineScope {
            val job =
                launch(InRefresh) {
                    do {
                        refreshAgain = false
                        refreshOnce()
                    } while (refreshAgain)
                }
            flight = job
            mutable.update { it.copy(isRefreshing = true) }
            try {
                job.join()
            } finally {
                flight = null
                mutable.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private suspend fun refreshOnce() {
        val account = scopeProvider()
        activate(account)
        if (account == ClearList.GUEST_SCOPE) return
        var applyNeeded = false
        for (page in 0 until MAX_PAGES) {
            val reply =
                try {
                    statePage(account)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val error = InboxApiError.from(e)
                    if (scopeProvider() == account) mutable.update { it.copy(lastError = error) }
                    break
                }
            if (scopeProvider() != account || scope != account) return
            mutable.update { it.copy(lastError = null) }
            for (row in reply.imports) imports[row.id] = row
            for (row in reply.actions) actions[row.id] = row.copy(accountScope = account)
            cursor = reply.cursor ?: cursor
            serverUnresolved = reply.unresolved
            applyNeeded = true
            if (!reply.more) break
        }
        if (scopeProvider() != account) return
        saveCache()
        reconcileOutbox(account)
        rebuild()
        if (applyNeeded) {
            applyApproved(account)
            resumeChoices(account)
            if (readLevels(account)) {
                fileOwnPlaces(account)
                notePlaced(account)
                fileLearned(account)
                workOutOffer(account)
            }
        }
    }

    /**
     * Receipts and recipes go to their own place without being asked about ([InboxSelfFiling]). One that can't be saved
     * waits, as does everything while there is no connection.
     */
    private suspend fun fileOwnPlaces(account: String) {
        val levels = mutable.value.levels
        val ready =
            actions.values.filter { it.accountScope == account && it.id !in selfTried && InboxSelfFiling.files(it, levels) }
        for (action in ready.sortedBy { it.createdAt.orEmpty() }) {
            selfTried += action.id
            val outcome = decide(action, InboxDecision.Confirm)
            if (scopeProvider() != account || scope != account) return
            when (outcome) {
                is InboxDecisionOutcome.Done ->
                    if (outcome.action.state != "proposed") filing(account).changeByItself { it.filedItself(action.id) }
                InboxDecisionOutcome.Dismissed -> Unit
                // Not said yet, or said elsewhere: the next refresh knows.
                is InboxDecisionOutcome.Failed, InboxDecisionOutcome.Stale, InboxDecisionOutcome.Busy -> selfTried -= action.id
            }
        }
        rebuild()
    }

    // MARK: Filing by itself, once agreed

    /**
     * What the person put, moved or took back since the last look ([FilingLearned.look]). Where a thing is now counts, however
     * it got there: "Kept for later" and trips say nothing of where things like it go.
     */
    private suspend fun notePlaced(account: String) {
        if (!mutable.value.canChoose) return
        val mine =
            actions.values.filter {
                it.accountScope == account &&
                    it.kind in InboxSelfFiling.placed &&
                    it.state in setOf("applied", "undone") &&
                    it.chosen?.let { to -> !to.calendar && to.kind in setOf("list", "project", "group", "keep") } == true
            }
        if (mine.isEmpty()) return
        val places = applier.places(account)
        val lists = places.lists.associateBy { it.id.toString() }
        val items = applier.allItems(account)
        val holding = HashMap<String, ClearList>()
        for (list in places.lists) for (item in items[list.key].orEmpty()) holding[item.id.toString()] = list
        val kept = keptListId(account)

        fun record(action: InboxActionRow): String? {
            val ids = (action.plansPayload as? JsonObject)?.get("new_ids") as? JsonObject
            val id = ids?.get("item") ?: (ids?.get("items") as? JsonArray ?: ids?.get("plans") as? JsonArray)?.firstOrNull()
            return id.string()?.lowercase()
        }

        // Null where it is nowhere that says anything. An item that is gone was where it was put.
        fun place(action: InboxActionRow): String? {
            val held = record(action)?.let(holding::get)
            val list = held?.let { lists[it.treeRootId.toString()] ?: it } ?: action.chosen?.id?.let(lists::get)
            if (list == null || list.id == kept) return null
            val kind = InboxPlaces.kindOf(list)
            return Destination(false, kind, list.id.toString()).place.takeIf { kind == "list" || kind == "project" }
        }
        val standings =
            mine
                .mapNotNull { action ->
                    val place = if (action.state == "applied") place(action) else null
                    if (place == null && action.state != "undone") return@mapNotNull null
                    FilingLearned.Standing(action.id, place, action.updatedAt ?: action.createdAt ?: "")
                }.sortedWith(compareBy({ it.at }, { it.id }))
        val memory = filing(account)
        val before = memory.byItself
        val after = before.look(standings) { thing(actions.getValue(it)) }
        if (after == before) return
        memory.changeByItself { after }
        learningChanged()
    }

    private fun thing(action: InboxActionRow) = InboxSelfFiling.thing(action, imports[action.importId], kinds())

    private fun asksAbout(action: InboxActionRow) = InboxSelfFiling.asks(mutable.value.levels[itemType(action)])

    /**
     * Puts what waits where the patterns the person agreed to say. A list others have joined since is asked about, and so is
     * something started in another list.
     */
    private suspend fun fileLearned(account: String) {
        val memory = filing(account).byItself
        val agreed = memory.agreed.orEmpty()
        if (!mutable.value.canChoose || agreed.isEmpty()) return
        val waiting =
            actions.values.filter { action ->
                action.accountScope == account &&
                    action.id !in selfTried &&
                    !asksAbout(action) &&
                    InboxSelfFiling.mayPlace(action, actions.values.filter { it.importId == action.importId }) &&
                    (imports[action.importId]?.origin as? JsonObject).string("kind").let { it == null || it == "item" }
            }
        for (action in waiting.sortedBy { it.createdAt.orEmpty() }) {
            val rule = FilingPatterns.place(thing(action), agreed, memory.placed.orEmpty()) ?: continue
            val place = destinationAt(rule.place) ?: continue
            val list = (applier.places(account).target(place) as? InboxPlaces.Target.Into)?.list ?: continue
            if (!rule.shared && list.isSharedRemotely) continue
            selfTried += action.id
            choose(action, place, rule = rule)
            if (scopeProvider() != account || scope != account) return
            // Not said yet: the next refresh tries again.
            val now = actions[action.id]
            if (now?.state == "proposed" && now.handedBack == null) selfTried -= action.id
        }
    }

    /**
     * Where the last things like it went, for the first suggestion. For a thing with a reading only where who makes it or
     * whom it is for says so: the rest [DestinationSuggest] weighs itself. Null too where the person asked to be asked.
     */
    private fun usual(action: InboxActionRow): FilingPatterns.Found? {
        if (!mutable.value.canChoose || mutable.value.levels[itemType(action)] == "ask") return null
        val placed = filing(action.accountScope.ifEmpty { scopeProvider() }).byItself.placed
        if (placed.isNullOrEmpty()) return null
        val found = FilingPatterns.found(thing(action), placed, FilingPatterns.HINT) ?: return null
        return found.takeIf { action.kind != "item.save" || it.pattern.by != null || it.pattern.who != null }
    }

    /**
     * Where the last things like it went comes first, but for where it was started and a rule of the person's own. The
     * suggestions with it, and whether it may be preselected (null: the first is as it was).
     */
    private fun lead(
        usual: FilingPatterns.Found,
        containers: List<DestinationContainer>,
        suggestions: List<DestinationSuggestion>,
    ): Pair<List<DestinationSuggestion>, Boolean?>? {
        val place = destinationAt(usual.place) ?: return null
        val container =
            DestinationSuggest.eligible(containers).firstOrNull { it.id == place.id && it.kind == place.kind } ?: return null
        val own = setOf("startedHere", "rule")
        val rest = suggestions.filterNot { it.destination == place && it.reason !in own }
        val first = rest.takeWhile { it.reason in own }.size
        if (first > 0 && rest.first().destination == place) return rest to null
        val pattern =
            DestinationSuggestion(false, place.kind, place.id, "pattern", count = usual.run, words = listOf(words(usual.pattern)))
        val all = (rest.take(first) + pattern + rest.drop(first)).take(DestinationSuggest.MAX_SUGGESTIONS)
        // Two alike is a hint, three a habit. A list others see is never chosen for the person.
        return all to if (first == 0) usual.run > FilingPatterns.HINT && !container.shared else null
    }

    private suspend fun workOutOffer(account: String) {
        val memory = filing(account).byItself
        val quiet =
            memory.placed
                .orEmpty()
                .takeLast(8)
                .map { it.id }
                .filter { id -> actions[id]?.let(::asksAbout) == true }
                .toSet()
        val from =
            memory.placed.orEmpty().map { "${it.id} ${it.place}" } +
                memory.agreed.orEmpty().map { it.id } +
                memory.declined.orEmpty().map { it.toString() } +
                quiet.sorted()
        if (!mutable.value.canChoose || from == offeredFrom) return
        val found = withContext(io) { memory.offer { it in quiet } }
        if (scopeProvider() != account || scope != account) return
        offeredFrom = from
        val offer =
            found?.let {
                val place = destinationAt(it.place) ?: return@let null
                val list = (applier.places(account).target(place) as? InboxPlaces.Target.Into)?.list ?: return@let null
                FilingOffer(it, words(it.pattern), list.name, list.isSharedRemotely)
            }
        mutable.update { it.copy(offer = offer) }
    }

    /** A pattern in words ("T-Shirt from Abercrombie & Fitch"). */
    public fun words(pattern: FilingPattern): String = pattern.words(kinds())

    /** The pattern something in the row was filed by, in words. */
    public fun filedAbout(row: InboxRow): String? =
        filing()
            .byItself.itself
            ?.firstOrNull { one -> one.rule != null && row.actions.any { it.id == one.id } }
            ?.about

    /** "Yes, File Them": from now on, and what waits already goes there too. "Not Now" asks again after more of them. */
    public suspend fun answer(
        offer: FilingOffer,
        yes: Boolean,
    ) {
        filing().changeByItself { if (yes) it.agree(offer.found, offer.shared) else it.decline(offer.found) }
        mutable.update { it.copy(offer = null) }
        learningChanged()
        if (yes) refresh() else workOutOffer(scopeProvider())
    }

    /** One page of the state: `inbox_state_v2` while ClearList V2 is on and the server has it, else `inbox_state`. */
    private suspend fun statePage(account: String): InboxStateReply {
        val wantsChoosing = destinations() && !v2Missing
        // Rows that haven't changed aren't sent again, so the other call starts from the beginning.
        if ((contract == 2) != wantsChoosing) {
            contract = if (wantsChoosing) 2 else 1
            cursor = null
        }
        if (wantsChoosing) {
            val reply = api.stateV2(cursor, pageSize)
            if (reply != null) {
                if (scopeProvider() == account) mutable.update { it.copy(canChoose = reply.destinations, universal = reply.universal) }
                if (scopeProvider() == account) noteUniversal(reply.universal)
                // A server that reads this way has the columns too (§19.3).
                if (reply.universal) UniversalColumns.seen()
                return reply
            }
            if (scopeProvider() != account) throw InboxApiError.Cancelled
            v2Missing = true
            contract = 1
            cursor = null
        }
        mutable.update { it.copy(canChoose = false, universal = false) }
        noteUniversal(false)
        return api.state(cursor, pageSize)
    }

    /** False where choosing is off, and while the person's levels aren't known: then nothing is saved by itself. */
    private suspend fun readLevels(account: String): Boolean {
        if (!mutable.value.canChoose) {
            mutable.update { it.copy(levels = emptyMap()) }
            return false
        }
        val read = quietly { api.autonomy() } ?: return false
        if (scopeProvider() != account || scope != account) return false
        mutable.update { state -> state.copy(levels = read.mapNotNull { row -> row.level?.let { row.type to it } }.toMap()) }
        return true
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    // MARK: Apply

    private suspend fun applyApproved(account: String) {
        val todo = actions.values.filter { it.accountScope == account }
        val results = applier.process(todo)
        if (scopeProvider() != account || scope != account) return
        var changed = false
        val suggestions = HashMap<String, List<InboxSuggestedItem>>()
        for (result in results) {
            result.reply?.let {
                absorb(it, account)
                changed = true
            }
            val outcome = result.outcome
            if (outcome is InboxApplyOutcome.Applied) {
                val id = result.actionId.toString().lowercase()
                if (outcome.suggestions.isNotEmpty()) suggestions[id] = outcome.suggestions
                if (outcome.created > 0) noteFiled(id)
            }
        }
        // `process` compensated the undone actions this device had applied; what it kept is the person's to see.
        val kept = HashMap<String, List<UUID>>()
        for ((id, report) in applier.undoReports) if (report.kept.isNotEmpty()) kept[id.toString().lowercase()] = report.kept
        if (suggestions.isNotEmpty() || kept.isNotEmpty()) {
            mutable.update { it.copy(suggestionsByAction = it.suggestionsByAction + suggestions, keptByUndo = it.keptByUndo + kept) }
            changed = true
        }
        if (changed) {
            saveCache()
            rebuild()
        }
    }

    /** Keeps a writer's answer: the action, its import and the account's unresolved count. */
    private fun absorb(
        reply: InboxActionReply,
        account: String,
    ) {
        val old = actions[reply.action.id]
        var action = reply.action.copy(accountScope = account)
        // The older writers don't send what `inbox_state_v2` adds: keep what is held.
        if (action.apply == null && old != null) {
            action = action.copy(apply = old.apply, destination = old.destination, askedAgain = old.askedAgain, undo = old.undo)
        }
        actions[action.id] = action
        reply.import?.let {
            val held = imports[it.id]
            imports[it.id] =
                it.copy(
                    details = it.details ?: held?.details,
                    booking = it.booking ?: held?.booking,
                    origin = it.origin ?: held?.origin,
                )
        }
        reply.unresolved?.let { serverUnresolved = it }
    }

    // MARK: Decide and undo

    /** Confirms, corrects or dismisses a proposal with the version the person saw. */
    public suspend fun decide(
        action: InboxActionRow,
        decision: InboxDecision,
    ): InboxDecisionOutcome {
        val account = scopeProvider()
        if (account == ClearList.GUEST_SCOPE ||
            action.accountScope != account
        ) {
            return InboxDecisionOutcome.Failed(InboxApiError.Unauthorized)
        }
        val id = Ids.parse(action.id) ?: return InboxDecisionOutcome.Failed(InboxApiError.Malformed)
        // Where some of the message's bookings are on a trip already, only the others are added.
        val add = newPlansOnly(action)
        val asked =
            when {
                add.isEmpty() -> decision
                decision == InboxDecision.Confirm -> narrowedDecision(action.payload, add) ?: decision
                decision is InboxDecision.Correct -> narrowedDecision(decision.payload, add) ?: decision
                else -> decision
            }
        // Closing an action after something in it was accepted records it as reviewed, not dismissed.
        val closing =
            if (asked == InboxDecision.Dismiss && InboxBooking.dismissal(bookingAnswers(action.id)) == "reviewed") {
                InboxDecision.Reviewed
            } else {
                asked
            }
        val result =
            try {
                when (closing) {
                    InboxDecision.Confirm -> api.decide(id, InboxApi.Decision.CONFIRM, version = action.version)
                    is InboxDecision.Correct -> api.decide(id, InboxApi.Decision.CORRECT, closing.payload, action.version)
                    InboxDecision.Dismiss -> api.decide(id, InboxApi.Decision.DISMISS, version = action.version)
                    InboxDecision.Reviewed ->
                        api.markReviewed(id, action.version)
                            ?: api.decide(id, InboxApi.Decision.DISMISS, version = action.version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return failure(InboxApiError.from(e))
            }
        if (scopeProvider() != account) return InboxDecisionOutcome.Failed(InboxApiError.Cancelled)
        if (closing == InboxDecision.Dismiss || closing == InboxDecision.Reviewed) {
            InboxBookingAnswers(applier.prefs, account).clear(action.id)
        }
        // A dismissed item counts for nothing.
        if (closing == InboxDecision.Dismiss && action.kind.startsWith("item.")) forgetChoice(action, account)
        absorb(result, account)
        saveCache()
        reconcileOutbox(account)
        rebuild()
        // An approved action is applied now, without waiting for the next poll.
        if (result.action.state == "approved") applyApproved(account)
        return InboxDecisionOutcome.Done(actions[action.id] ?: result.action)
    }

    /**
     * Undoes an applied action: the server records the intent, then this device removes what it inserted and the person hasn't
     * edited. [keptByUndo] lists what was kept.
     */
    public suspend fun undo(action: InboxActionRow): InboxDecisionOutcome {
        val account = scopeProvider()
        if (account == ClearList.GUEST_SCOPE ||
            action.accountScope != account
        ) {
            return InboxDecisionOutcome.Failed(InboxApiError.Unauthorized)
        }
        val id = Ids.parse(action.id) ?: return InboxDecisionOutcome.Failed(InboxApiError.Malformed)
        val entries = if (action.calendarOutcome != null && action.calendarStays) calendarDrafts(action).size.coerceAtLeast(1) else 0
        val result =
            try {
                api.undo(id, action.version)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return failure(InboxApiError.from(e))
            }
        if (scopeProvider() != account) return InboxDecisionOutcome.Failed(InboxApiError.Cancelled)
        absorb(result, account)
        if (!filing(account).byItself.isSelfFiled(action.id)) forgetChoice(actions[action.id] ?: result.action, account)
        notePlaced(account)
        applier.compensate(actions[action.id] ?: result.action.copy(accountScope = account))
        applier.undoReports[id]?.takeIf { it.kept.isNotEmpty() }?.let { report ->
            mutable.update { it.copy(keptByUndo = it.keptByUndo + (action.id.lowercase() to report.kept)) }
        }
        saveCache()
        reconcileOutbox(account)
        rebuild()
        takeBackFromCalendar(action.id.lowercase(), account, entries)
        return InboxDecisionOutcome.Done(actions[action.id] ?: result.action)
    }

    /** [entries]: how many may be in the calendar. The ones this phone never found stay, and that is said. */
    private suspend fun takeBackFromCalendar(
        action: String,
        account: String,
        entries: Int,
    ) {
        val results = calendar?.takeBack(account, action).orEmpty()
        val stays = results.size < entries
        if ((results.isEmpty() && !stays) || scopeProvider() != account) return
        val changed = results.mapNotNull { (added, result) -> (result as? InboxCalendarUndo.Changed)?.let { added to it.title } }
        val taken = results.map { it.second }.filterNot { it is InboxCalendarUndo.Changed }.distinct()
        val said = if (stays) taken + InboxCalendarUndo.Stays else taken
        mutable.update {
            it.copy(
                calendarNotes = it.calendarNotes + (action to said),
                calendarAsk =
                    if (changed.isEmpty()) {
                        it.calendarAsk
                    } else {
                        InboxCalendarAsk(action, changed.map { pair -> pair.first }, changed.map { pair -> pair.second })
                    },
            )
        }
    }

    /** The answer about the first changed entry: remove it, or keep it. */
    public suspend fun answerCalendarAsk(remove: Boolean) {
        val ask = mutable.value.calendarAsk ?: return
        val added = ask.events.firstOrNull() ?: return
        val additions = calendar ?: return
        val account = scopeProvider()
        val rest = ask.copy(events = ask.events.drop(1), titles = ask.titles.drop(1)).takeIf { it.events.isNotEmpty() }
        mutable.update { it.copy(calendarAsk = null) }
        val result = if (remove) additions.remove(added, evenIfChanged = true) else InboxCalendarUndo.Left
        if (scopeProvider() != account) return
        additions.keep(account, ask.action, additions.added(account, ask.action).filterNot { it == added })
        mutable.update {
            it.copy(
                calendarNotes = it.calendarNotes + (ask.action to (it.calendarNotes[ask.action].orEmpty() + result).distinct()),
                calendarAsk = rest,
            )
        }
    }

    /**
     * Dismisses a capture that waits with nothing to decide ([InboxRow.canDismiss]). One that never reached the server exists only
     * in the outbox, so it is removed there, online or not.
     */
    public suspend fun dismiss(row: InboxRow): InboxDecisionOutcome {
        val account = scopeProvider()
        if (account == ClearList.GUEST_SCOPE || scope != account) return InboxDecisionOutcome.Failed(InboxApiError.Unauthorized)
        val importId = row.importId
        val id = Ids.parse(importId ?: row.id) ?: return InboxDecisionOutcome.Failed(InboxApiError.Malformed)
        if (importId == null) {
            val removed = withContext(io) { runCatching { outbox()?.remove(id, account) } }
            if (removed.isFailure) return InboxDecisionOutcome.Failed(InboxApiError.Malformed)
            rebuild()
            return InboxDecisionOutcome.Dismissed
        }
        try {
            val reply = api.dismissImport(id)
            if (scopeProvider() != account || scope != account) return InboxDecisionOutcome.Failed(InboxApiError.Cancelled)
            imports[reply.import.id] = reply.import
            reply.unresolved?.let { serverUnresolved = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val refused = InboxApiError.from(e)
            val outcome = failure(refused)
            if (scopeProvider() != account || scope != account) return InboxDecisionOutcome.Failed(InboxApiError.Cancelled)
            // Fetched again and nothing moved: the server refuses it (one that can't dismiss these yet), so say that and not that
            // it changed.
            if (outcome != InboxDecisionOutcome.Stale || rows.none { it.id == row.id && it.canDismiss }) return outcome
            if ((refused as? InboxApiError.Refused)?.hint != InboxApiError.Hint.NOT_FOUND) return InboxDecisionOutcome.Failed(refused)
            // The server no longer has it, and the state never names a deleted import: only this device's copy is left.
            imports.remove(importId)
            actions.values.removeAll { it.importId == importId }
        }
        saveCache()
        reconcileOutbox(account)
        rebuild()
        return InboxDecisionOutcome.Dismissed
    }

    private suspend fun failure(error: InboxApiError): InboxDecisionOutcome {
        if (error is InboxApiError.Refused) {
            when (error.hint) {
                InboxApiError.Hint.STALE_VERSION, InboxApiError.Hint.NOT_FOUND, InboxApiError.Hint.INVALID_STATE -> {
                    refresh()
                    return InboxDecisionOutcome.Stale
                }
                InboxApiError.Hint.CLAIMED -> {
                    refresh()
                    return InboxDecisionOutcome.Busy
                }
                else -> Unit
            }
        }
        return InboxDecisionOutcome.Failed(error)
    }

    // MARK: Choosing a destination (API_CONTRACT §15)

    /**
     * The person saved [action], as they read it, to [destination]. [inGroup] is the list picked inside a chosen group;
     * [payload] carries their corrections. The choice is online only; only its acknowledgement waits. [rule]: the pattern they
     * agreed to, where ClearList does this by itself.
     */
    public suspend fun choose(
        action: InboxActionRow,
        destination: Destination,
        inGroup: UUID? = null,
        payload: JsonElement? = null,
        rule: AgreedPattern? = null,
    ): InboxChoiceOutcome {
        val account = scopeProvider()
        val id = Ids.parse(action.id)
        if (account == ClearList.GUEST_SCOPE || action.accountScope != account || id == null) {
            return refused(InboxChoiceProblem.Failed(InboxApiError.Unauthorized))
        }
        // A second tap while the first is under way does nothing.
        if (!inFlight.add(action.id)) return InboxChoiceOutcome.Done()
        try {
            // Said first, so a filing finished after a kill still teaches nothing.
            if (rule != null || filing(account).byItself.isSelfFiled(action.id)) {
                val about = rule?.let { words(it.pattern) }
                filing(account).changeByItself {
                    if (rule != null) it.filedItself(action.id, rule, about) else it.notItself(action.id)
                }
            }
            val kind = destination.kind
            var picked = inGroup
            // The device's own targets are checked first, so nothing is claimed for one that can't take the item.
            if (kind != null && kind != "newTrip" && kind != "item" && kind != "keep") {
                val places = applier.places(account)
                val target = places.target(destination, inGroup)
                if (target is InboxPlaces.Target.Unavailable) return refused(InboxChoiceProblem.AskedAgain(target.reason))
                if (kind == "group" && picked == null) picked = (target as InboxPlaces.Target.Into).list.id
            }
            // Where some of the message's bookings are on a trip already, only the others are filed.
            val add = newPlansOnly(action)
            val filing =
                if (add.isEmpty()) payload else ((payload ?: action.applyPayload) as? JsonObject)?.let { InboxBooking.narrowed(it, add) }
            val journal = InboxChoiceJournal(applier.prefs, account)
            journal.update(id) { it.copy(list = picked?.toString()) }
            val reply =
                try {
                    api.choose(id, action.version, applier.deviceId(), destination.calendar, kind, destination.id, filing)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val error = InboxApiError.from(e)
                    // Offline, the choice may still have landed: the entry stays, and the next refresh sorts it out.
                    if (scopeProvider() == account && error is InboxApiError.Refused) {
                        journal.clear(id)
                        refresh()
                    }
                    val reason =
                        (error as? InboxApiError.Refused)
                            ?.takeIf { it.hint == InboxApiError.Hint.DESTINATION_UNAVAILABLE }
                            ?.detailsObject
                            ?.get("reason")
                            .string()
                    return refused(reason?.let(InboxChoiceProblem::AskedAgain) ?: problem(error))
                }
            if (scopeProvider() != account) return refused(problem(InboxApiError.Cancelled))
            absorb(reply, account)
            val outcome = file(action.id, account)
            if (rule == null && scopeProvider() == account && scope == account) {
                notePlaced(account)
                workOutOffer(account)
            }
            return outcome
        } finally {
            inFlight.remove(action.id)
        }
    }

    /** Files a choice this device holds the claim for, and answers the calendar entries it still wants. */
    private suspend fun file(
        id: String,
        account: String,
    ): InboxChoiceOutcome {
        val row = actions[id]
        val destination = row?.chosen ?: return finishChoice(account, InboxChoiceOutcome.Done())
        if (destination.kind != null) {
            val result = applier.fileChoice(row)
            if (scopeProvider() != account || scope != account) return refused(problem(InboxApiError.Cancelled))
            result.reply?.let { absorb(it, account) }
            when (val outcome = result.outcome) {
                InboxApplyOutcome.SentToReview ->
                    return finishChoice(
                        account,
                        refused(InboxChoiceProblem.AskedAgain(actions[id]?.handedBack?.reason ?: "failed")),
                    )
                is InboxApplyOutcome.Failed -> return finishChoice(account, refused(problem(outcome.error)))
                is InboxApplyOutcome.Applied -> {
                    if (outcome.created > 0) noteFiled(id)
                    if (row.kind == ITEM_SET_DETAILS_KIND && outcome.duplicatesSkipped > 0) noteValuesChanged(id)
                }
                else -> Unit
            }
            // What ClearList put there by itself is not the person's word.
            val learns = !filing(account).byItself.isSelfFiled(id)
            if (row.kind.startsWith("item.")) {
                noteItemChoice(row, destination, account, learns)
            } else if (learns && !destination.calendar) {
                learn(row, destination, account)
            }
        }
        val drafts = if (destination.calendar) calendarDrafts(actions[id] ?: row) else emptyList()
        return finishChoice(account, InboxChoiceOutcome.Done(drafts))
    }

    private suspend fun finishChoice(
        account: String,
        outcome: InboxChoiceOutcome,
    ): InboxChoiceOutcome {
        if (scopeProvider() != account || scope != account) return outcome
        saveCache()
        reconcileOutbox(account)
        rebuild()
        return outcome
    }

    /** The calendar entries for an action, filled from what the item printed. */
    public fun calendarDrafts(action: InboxActionRow): List<CalendarDraft> {
        if (!action.isDatedItem) return emptyList()
        return InboxCalendarEntries.drafts(action, InboxDetails.of(imports[action.importId]?.details), zone())
    }

    /**
     * Whether the phone's calendar app [opened] on the entry. That is all Android knows (§15.4): never that it was saved. It is
     * written down first, then sent; offline it is sent later.
     */
    public suspend fun calendarFinished(
        actionId: String,
        opened: Boolean,
    ) {
        val account = scopeProvider()
        val action = actions[actionId]
        val id = Ids.parse(actionId)
        val destination = action?.chosen
        if (account == ClearList.GUEST_SCOPE || id == null || destination == null || action.accountScope != account) return
        val before = action.calendarOutcome
        // Only ever surer: an entry already opened says nothing new.
        if (before == "opened" || before == "saved") return
        val journal = InboxChoiceJournal(applier.prefs, account)
        val applied = InboxAppliedLedger(applier.prefs, account).recorded(id)
        journal.update(id) {
            it.copy(
                calendar =
                    if (it.calendar == "opened") {
                        "opened"
                    } else if (opened) {
                        "opened"
                    } else {
                        "cancelled"
                    },
                applied = if (destination.kind != null) it.applied ?: applied else it.applied,
                unsent = true,
            )
        }
        // Counted once: an entry opened after there was no calendar app is the same choice.
        if (before != "cancelled") {
            if (opened) {
                learn(action, destination, account)
            } else if (destination.kind != null) {
                learn(action, destination.copy(calendar = false), account)
            }
        }
        val reply = applier.sendAck(id) ?: return
        if (scopeProvider() != account || scope != account) return
        absorb(reply, account)
        finishChoice(account, InboxChoiceOutcome.Done())
    }

    /** "Not Now" on a calendar-only choice that never reached the calendar: the item is asked again. */
    public suspend fun giveUp(action: InboxActionRow): InboxChoiceOutcome {
        val account = scopeProvider()
        if (account == ClearList.GUEST_SCOPE || action.accountScope != account || !inFlight.add(action.id)) {
            return InboxChoiceOutcome.Done()
        }
        try {
            val result = applier.release(action, "cancelled")
            if (scopeProvider() != account || scope != account) return refused(problem(InboxApiError.Cancelled))
            result.reply?.let { absorb(it, account) }
            (result.outcome as? InboxApplyOutcome.Failed)?.let { return refused(problem(it.error)) }
            return finishChoice(account, InboxChoiceOutcome.Done())
        } finally {
            inFlight.remove(action.id)
        }
    }

    /**
     * Takes over a choice left unfinished, here or (once its claim has run out) on another device: the target is checked again,
     * then filed.
     */
    public suspend fun resume(action: InboxActionRow): InboxChoiceOutcome {
        val account = scopeProvider()
        val id = Ids.parse(action.id)
        if (account == ClearList.GUEST_SCOPE || action.accountScope != account || id == null || !inFlight.add(action.id)) {
            return InboxChoiceOutcome.Done()
        }
        try {
            val reply =
                try {
                    api.resume(id, applier.deviceId())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val error = InboxApiError.from(e)
                    if (error is InboxApiError.Refused && scopeProvider() == account) refresh()
                    return refused(problem(error))
                }
            if (scopeProvider() != account || scope != account) return refused(problem(InboxApiError.Cancelled))
            absorb(reply, account)
            val reason = actions[action.id]?.handedBack?.reason
            if (reason != null) {
                InboxChoiceJournal(applier.prefs, account).clear(id)
                return finishChoice(account, refused(InboxChoiceProblem.AskedAgain(reason)))
            }
            return file(action.id, account)
        } finally {
            inFlight.remove(action.id)
        }
    }

    /**
     * After a refresh: finishes choices this device claimed but never filed (a kill in between), sends what is still owed, and
     * drops the journal entries that are done. The calendar is never opened by itself.
     */
    private suspend fun resumeChoices(account: String) {
        val journal = InboxChoiceJournal(applier.prefs, account)
        val device = applier.deviceId()
        val mine =
            actions.values.filter { action ->
                val id = Ids.parse(action.id) ?: return@filter false
                val chosen = action.chosen
                action.accountScope == account &&
                    action.state == "applying" &&
                    action.claimDevice?.let(Ids::parse) == device &&
                    action.id !in inFlight &&
                    (if (chosen != null) chosen.kind != null else journal.entry(id) != null)
            }
        for (action in mine) {
            val id = Ids.parse(action.id) ?: continue
            if (applier.hasMarker(id, account)) {
                val applied = InboxAppliedLedger(applier.prefs, account).recorded(id) ?: emptyMap()
                journal.update(id) { it.copy(applied = applied, unsent = true) }
            } else {
                resume(action)
            }
            if (scopeProvider() != account || scope != account) return
        }
        var changed = false
        for (key in journal.actionIds) {
            val id = Ids.parse(key) ?: continue
            if (key in inFlight) continue
            applier.sendAck(id)?.let {
                if (scopeProvider() != account || scope != account) return
                absorb(it, account)
                changed = true
            }
            // Done with: filed or handed back, and nothing left to say.
            val state = actions[key]?.state
            if (state != null && state != "applying" && state != "approved" && journal.entry(id)?.unsent == false) journal.clear(id)
        }
        if (changed) finishChoice(account, InboxChoiceOutcome.Done())
    }

    /** What the review screen offers for [action] on this device, read now. */
    public suspend fun choiceModel(action: InboxActionRow): InboxChoiceModel {
        val account = action.accountScope.ifEmpty { scopeProvider() }
        val type = itemType(action)
        val model =
            InboxChoiceModel.make(
                action = action,
                details = imports[action.importId]?.details,
                places = applier.places(account),
                type = type,
                sender = sender(action),
                learning = InboxLearningStore(applier.prefs, account).state,
                level = mutable.value.levels[type],
                calendarAvailable = calendarDrafts(action).isNotEmpty(),
                today = TripTime.localDate(clock(), zone()),
            )
        val usual = if (model.dated) null else usual(action)
        val (suggestions, preselect) = usual?.let { lead(it, model.containers, model.suggestions) } ?: return model
        return model.copy(suggestions = suggestions, preselect = preselect ?: model.preselect)
    }

    /** A place's name, for a choice already made. */
    public suspend fun placeName(id: String): String? =
        applier
            .places(scopeProvider())
            .containers
            .firstOrNull { it.id == id }
            ?.name

    /** Whether this device holds the claim on [action]; and whether another's has run out. */
    public fun isClaimedHere(action: InboxActionRow): Boolean = action.claimDevice?.let(Ids::parse) == applier.deviceId()

    public fun claimRanOut(action: InboxActionRow): Boolean = action.claimUntil?.let(InboxPayloads::timestamp)?.isBefore(clock()) == true

    /** The levels of every type (§15.5); null when they can't be read. */
    public suspend fun autonomy(): List<InboxAutonomy>? = quietly { api.autonomy() }

    /** Sets (or with null, resets) a type's level; null when it couldn't be saved. */
    public suspend fun setAutonomy(
        type: String,
        level: String?,
    ): List<InboxAutonomy>? {
        val account = scopeProvider()
        val rows = quietly { api.setAutonomy(type, level) } ?: return null
        if (scopeProvider() == account && scope == account) {
            mutable.update { state -> state.copy(levels = rows.mapNotNull { row -> row.level?.let { row.type to it } }.toMap()) }
        }
        return rows
    }

    /** Settings ▸ Smart Inbox ▸ Forget What You've Learned. */
    public fun forgetLearning() {
        InboxLearningStore.removeAll(scopeProvider(), applier.prefs)
        filing().forgetLearning()
        mutable.update { it.copy(offer = null) }
        learningChanged()
    }

    /** What this phone remembers about things of any kind, for the signed-in account. */
    public fun filing(account: String = scopeProvider()): FilingMemory = FilingMemory(applier.prefs, account, clock)

    /** The lists a filing rule can point to, by name: groups and "Kept for later" aren't among them. */
    public suspend fun rulePlaces(): List<DestinationContainer> =
        DestinationSuggest
            .eligible(places())
            .filter { it.kind != "group" && it.id != keptListId(scopeProvider()).toString() }
            .sortedBy { it.name.lowercase() }

    public fun learnedToday(): Int = today()

    /** What one list is known by from the things the person filed there. */
    public data class KeptUnder(
        val list: String,
        val name: String,
        val words: List<String>,
        /** The items the words came with, for forgetting them. */
        val items: List<String>,
    )

    /** For each list, by name: the words that came with what is on it now. Things moved by hand count where they are. */
    public suspend fun keptUnder(): List<KeptUnder> {
        val account = scopeProvider()
        val kept = filing(account).keptUnder
        if (kept.isEmpty()) return emptyList()
        val items = applier.allItems(account)
        return applier
            .places(account)
            .lists
            .mapNotNull { list ->
                val held = items[list.key].orEmpty().map { it.id.toString() }.filter { it in kept }
                if (held.isEmpty()) return@mapNotNull null
                KeptUnder(list.id.toString(), list.name, held.flatMap { kept.getValue(it) }.distinct(), held)
            }.sortedBy { it.name.lowercase() }
    }

    /** Who an item is from, as the learner remembers it: the provider, else the site it was shared from. */
    private fun sender(action: InboxActionRow): String? {
        val row = imports[action.importId] ?: return null
        InboxDetails.of(row.details)?.provider?.let { return it }
        val url = row.url ?: (row.source as? JsonObject)?.get("url").string() ?: return null
        return runCatching { java.net.URI(url).host }.getOrNull()
    }

    private fun itemType(action: InboxActionRow): String {
        InboxDetails.of(imports[action.importId]?.details)?.type?.let { if (it != "notSure") return it }
        return when (action.kind) {
            "list.add_link" -> "link"
            "list.add_items" -> "shopping"
            else -> "notSure"
        }
    }

    private fun learningChanged() = mutable.update { it.copy(learningRevision = it.learningRevision + 1) }

    private fun learn(
        action: InboxActionRow,
        choice: Destination,
        account: String,
    ) {
        val id = Ids.parse(action.id) ?: return
        val journal = InboxChoiceJournal(applier.prefs, account)
        if (journal.entry(id)?.learned == true) return
        val store = InboxLearningStore(applier.prefs, account)
        val today = CivilDate.day(TripTime.localDate(clock(), zone())) ?: return
        store.save(DestinationLearning.record(store.state, itemType(action), sender(action), choice, today))
        journal.update(id) { it.copy(learned = true) }
        learningChanged()
    }

    /** An undone save stops counting. */
    private fun forgetChoice(
        action: InboxActionRow,
        account: String,
    ) {
        val choice = action.chosen ?: return
        if (action.kind.startsWith("item.")) {
            val meaning = meaningOf(action) ?: return
            val item = InboxItemPayloads.save(action.payload)?.itemId ?: return
            filing(account).forget(meaning, item, choice)
            learningChanged()
            return
        }
        val store = InboxLearningStore(applier.prefs, account)
        var state = DestinationLearning.undo(store.state, itemType(action), sender(action), choice)
        if (choice.calendar) {
            state = DestinationLearning.undo(state, itemType(action), sender(action), choice.copy(calendar = false))
        }
        store.save(state)
        learningChanged()
    }

    private fun refused(problem: InboxChoiceProblem): InboxChoiceOutcome = InboxChoiceOutcome.Refused(problem)

    private fun problem(error: InboxApiError): InboxChoiceProblem =
        when ((error as? InboxApiError.Refused)?.hint) {
            InboxApiError.Hint.UNAVAILABLE -> InboxChoiceProblem.Unavailable
            InboxApiError.Hint.CLAIMED -> InboxChoiceProblem.Busy
            InboxApiError.Hint.STALE_VERSION,
            InboxApiError.Hint.INVALID_STATE,
            InboxApiError.Hint.NOT_CHOSEN,
            InboxApiError.Hint.NOT_FOUND,
            -> InboxChoiceProblem.Stale
            InboxApiError.Hint.STALE_DETAILS -> InboxChoiceProblem.StaleDetails
            else -> InboxChoiceProblem.Failed(error)
        }

    // MARK: Just filed (V2 G8)

    /** Says where an item went, once its records are here. Only with ClearList V2 on. */
    private suspend fun noteFiled(id: String) {
        if (!destinations()) return
        val action = actions[id]?.takeIf { it.kind in ADDING_KINDS } ?: return
        // Filed here even while the server hasn't heard yet.
        val place =
            when (val found = applier.destination(action.copy(state = "applied"))) {
                is InboxApplier.Destination.ListOrTrip ->
                    applier.allLists(action.accountScope).firstOrNull { it.id == found.id }?.let { InboxFiledPlace.Named(it.name) }
                is InboxApplier.Destination.ReceiptDetail -> InboxFiledPlace.Receipts
                is InboxApplier.Destination.RecipePage -> InboxFiledPlace.Recipes
                null -> InboxFiledPlace.Bills.takeIf { action.kind == "expense.create" || action.kind == "bill.draft_split" }
            } ?: return
        if (scope != action.accountScope) return
        mutable.update {
            val serial = (it.filed?.serial ?: 0) + 1
            it.copy(filed = InboxFiledNotice(action.id, place, serial, canUndo = actions[id]?.state == "applied"))
        }
    }

    private fun noteValuesChanged(id: String) {
        if (!destinations()) return
        mutable.update {
            val serial = (it.filed?.serial ?: 0) + 1
            val place = InboxFiledPlace.Named("")
            it.copy(filed = InboxFiledNotice(id, place, serial, canUndo = false, note = InboxFiledNote.ValuesChanged))
        }
    }

    /** V2: where [action]'s photo was taken, kept on this phone; linked to the [item] it is proposed as. */
    public fun capturePlace(
        action: InboxActionRow,
        item: UUID,
    ): CaptureLocationStore.Record? {
        val capture = imports[action.importId]?.captureId ?: return null
        val places = CaptureLocationStore(applier.prefs, scopeProvider())
        places.link(capture, item, clock())
        return places.record(capture, clock())
    }

    public fun keepCapturePlace(
        record: CaptureLocationStore.Record,
        keep: Boolean,
    ) {
        val places = CaptureLocationStore(applier.prefs, scopeProvider())
        if (keep) places.add(record, clock()) else places.remove(record.captureId, clock())
    }

    public fun dismissFiled(): Unit = mutable.update { it.copy(filed = null) }

    /** The inbox sheet came over the app, or left it. */
    public fun setSheetOpen(open: Boolean): Unit = mutable.update { it.copy(sheetOpen = open) }

    public suspend fun undoFiled() {
        val notice = mutable.value.filed ?: return
        val action = actions[notice.actionId] ?: return
        val outcome = undo(action)
        val kept = mutable.value.keptByUndo[action.id.lowercase()].orEmpty()
        val note =
            when {
                outcome !is InboxDecisionOutcome.Done -> InboxFiledNote.Failed(outcome)
                kept.isNotEmpty() -> InboxFiledNote.Kept(kept.size)
                else -> InboxFiledNote.Undone
            }
        mutable.update {
            val calendar = it.calendarNotes[action.id.lowercase()].orEmpty()
            it.copy(filed = notice.copy(serial = notice.serial + 1, canUndo = false, note = note, calendar = calendar))
        }
    }

    // MARK: Bookings (V2 G1)

    private fun bookingStamp(planId: UUID): InboxBooking.Stamp? {
        if (!destinations()) return null
        val wanted = planId.toString().lowercase()
        for (action in actions.values) {
            if (action.kind != "trip.add_plans") continue
            val ids = ((action.plansPayload as? JsonObject)?.get("new_ids") as? JsonObject)?.get("plans") as? JsonArray ?: continue
            val index = ids.indexOfFirst { it.string()?.lowercase() == wanted }
            if (index < 0) continue
            val details = InboxDetails.of(imports[action.importId]?.details) ?: continue
            val facts = details.facts.map { it.plan to it.facts }
            // The first plan of the message, which a narrowed action may no longer add.
            val first =
                details.facts
                    .firstOrNull()
                    ?.plan
                    ?.let { it.lowercase() == wanted } ?: (index == 0)
            return InboxBooking.stamp(wanted, first, facts, details.cancelBy, details.cancelByZoneAssumed, details.sentAt)
        }
        return null
    }

    public fun bookingAnswers(actionId: String): Map<String, Boolean> =
        InboxBookingAnswers(applier.prefs, scopeProvider()).answers(actionId)

    /** The Booking Changes sheet's own view of the answers for one action. */
    public fun bookingAnswering(actionId: String): InboxBookingAnswering =
        InboxBookingAnswering({ bookingAnswers(actionId) }, { part, accepted -> answerBooking(actionId, part, accepted) })

    public fun answerBooking(
        actionId: String,
        part: String,
        accepted: Boolean,
    ): Unit = InboxBookingAnswers(applier.prefs, scopeProvider()).record(actionId, part, accepted)

    /** Whether the person was left with only the new plans of this action. */
    private fun isNarrowed(actionId: UUID): Boolean {
        val action = actions.values.firstOrNull { it.uuid == actionId && it.kind == "trip.add_plans" } ?: return false
        val details = InboxDetails.of(imports[action.importId]?.details) ?: return false
        return InboxBooking.isNarrowed(planIds(action), details.facts.mapNotNull { it.plan })
    }

    /** The only plans confirming [action] may add; empty when it adds what it says. */
    private suspend fun newPlansOnly(action: InboxActionRow): List<String> =
        if (action.kind == "trip.add_plans") bookingReview(action)?.review?.add.orEmpty() else emptyList()

    private fun narrowedDecision(
        payload: JsonElement,
        add: List<String>,
    ): InboxDecision? = (payload as? JsonObject)?.let { InboxDecision.Correct(InboxBooking.narrowed(it, add)) }

    private fun planIds(action: InboxActionRow): List<String> =
        (((action.plansPayload as? JsonObject)?.get("new_ids") as? JsonObject)?.get("plans") as? JsonArray)
            .orEmpty()
            .mapNotNull { it.string()?.lowercase() }

    /** The Booking Changes sheet for the next part still to answer; null when there is nothing to ask. */
    public suspend fun bookingRequest(action: InboxActionRow): InboxBookingRequest? = bookingReview(action)?.request

    /** Where a proposed confirmation about a booking already on a trip stands. Nothing is written by asking. */
    public suspend fun bookingReview(action: InboxActionRow): InboxBookingReview? {
        if (!destinations() || action.state != "proposed" || action.kind !in BOOKING_KINDS) return null
        val row = imports[action.importId] ?: return null
        val details = InboxDetails.of(row.details) ?: return null
        val booking = row.booking as? JsonObject
        val legs = (booking?.get("plans") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val references = details.facts.mapNotNull { BookingChange.key(it.facts.reference) }.toSet()
        if (legs.isEmpty() && references.isEmpty()) return null

        // Plans on a trip this account sees.
        val trips =
            applier
                .allLists(action.accountScope)
                .filter { it.isItinerary && it.parentListId == null }
                .map { root ->
                    TripHubFacts(
                        root,
                        applier.lists.observeTree(root.id, action.accountScope).first(),
                        applier.lists.observeTreeItems(root.id, action.accountScope).first(),
                        zone(),
                    )
                }
        val plans = trips.flatMap { trip -> trip.lists.flatMap(trip::plans).map { trip to it } }

        val saidAt =
            (booking?.get("sent_at").string() ?: booking?.get("captured_at").string())?.let(InboxPayloads::timestamp)?.epochSecond
        var candidates =
            legs.mapNotNull { leg ->
                val wanted = leg["plan"].string()?.lowercase() ?: return@mapNotNull null
                val (trip, item) = plans.firstOrNull { it.second.id.toString() == wanted } ?: return@mapNotNull null
                val facts = (leg["said"] as? JsonObject)?.let(InboxDetails::bookingFacts) ?: return@mapNotNull null
                // What this device was last shown, when that is newer than what the server holds.
                val newer = item.bookingSaid?.let { (it.sentAt ?: 0) > (saidAt ?: 0) } == true
                Triple(trip, item, if (newer) null else BookingSaid(facts, saidAt))
            }
        if (candidates.isEmpty()) {
            // Booked another way: the same reference.
            candidates =
                plans
                    .filter { BookingChange.key(it.second.bookingRef) in references }
                    .map { Triple(it.first, it.second, null) }
        }

        val cancels = details.cancels || action.kind == "trip.cancel_plans"
        val requests = mutableListOf<InboxBookingRequest>()
        val pairings = mutableListOf<InboxBooking.Pairing>()
        for ((trip, plan, said) in candidates) {
            val item = TripBookings.checkIn(plan, trip)
            var messages = details.facts.map { it.plan?.lowercase() to it.facts }
            // A cancellation may print no more than the booking it cancels.
            val last = said ?: item.bookingSaid
            if (messages.isEmpty() && cancels && last != null) messages = listOf(null to last.facts)
            for ((index, read) in messages.withIndex()) {
                val (plannedAs, message) = read
                val captured =
                    if (index == 0) message.copy(cancelBy = message.cancelBy ?: CancelBy.parse(details.cancelBy)?.text) else message
                requests +=
                    InboxBookingRequest(
                        trip.root.id,
                        item.id,
                        captured,
                        details.sentAt,
                        said,
                        cancels,
                        details.cancelByZoneAssumed,
                    )
                val input = TripBookings.input(item, trip, captured, details.sentAt, said, cancels, details.cancelByZoneAssumed)
                pairings += InboxBooking.Pairing(plannedAs, item.id.toString().lowercase(), input)
            }
        }
        val review =
            InboxBooking.review(action.kind == "trip.add_plans", cancels, planIds(action), pairings, bookingAnswers(action.id))
        return InboxBookingReview(review, review.next?.let(requests::get))
    }

    // MARK: What it learned (V2 G8), worked out here with no request

    private fun learningStore() = InboxLearningStore(applier.prefs, scopeProvider())

    private fun today(): Int = CivilDate.day(TripTime.localDate(clock(), zone())) ?: 0

    /** The item `item.set_details` is for, as it is here now; null when it has gone. */
    public suspend fun detailTarget(item: UUID): InboxDetailTarget? =
        applier.locate(item, scopeProvider())?.let { (list, found) ->
            InboxDetailTarget(found.name, found.factsJson, applier.canAdd(list), found, list.isTripNode)
        }

    /** Where an `item.save` might go, ranked, each with why (§19.5). Nothing is chosen for the person. */
    public suspend fun saveModel(action: InboxActionRow): InboxSaveModel? {
        val account = action.accountScope.ifEmpty { scopeProvider() }
        val save = InboxItemPayloads.save(action.payload) ?: return null
        val places = applier.places(account)
        val items = applier.allItems(account)
        val understanding = imports[action.importId]?.understanding
        val model =
            saveModel(
                save,
                imports[action.importId]?.origin,
                places.containers,
                places.lists,
                { items[it.key].orEmpty() },
                account,
                TripTime.localDate(clock(), zone()),
                InboxLearningStore(applier.prefs, account).state,
                InboxMeaningStore(applier.prefs, account).state,
                subjectWords(understanding, save.facts, "belongs"),
                filing(account).rules.map { it.rule },
                filing(account).chosen,
                filing(account).keptUnder,
                filing(account).about,
                ListAboutReader.choice(subjectOf(understanding, save.facts)?.get("choice"), places, items, filing(account)),
            ).copy(
                missing = missingLabels(understanding, save.facts),
                contradictions = subjectWords(understanding, save.facts, "contradictions"),
            )
        val (suggestions, preselect) = usual(action)?.let { lead(it, places.containers, model.suggestions) } ?: return model
        return model.copy(suggestions = suggestions, preselect = preselect ?: model.preselect, newList = null)
    }

    /** What accepting will do beside `facts`; kept until the action is undone. */
    public fun setHomes(
        action: InboxActionRow,
        homes: InboxHomes,
    ) {
        val id = Ids.parse(action.id) ?: return
        InboxHomesStore(applier.prefs, scopeProvider()).set(id, homes)
    }

    private fun meaningOf(action: InboxActionRow): CaptureMeaning? {
        val save = InboxItemPayloads.save(action.applyPayload) ?: InboxItemPayloads.save(action.payload) ?: return null
        return CaptureMeaning.of(factsOf(JsonObject(save.facts - "source").toString()) ?: ItemFacts(), save.title)
    }

    /** What an accepted proposal leaves on this device: the capture's missing labels, and where things like it go. */
    private fun noteItemChoice(
        action: InboxActionRow,
        choice: Destination,
        account: String,
        learns: Boolean = true,
    ) {
        val save = InboxItemPayloads.save(action.payload)
        val item = save?.itemId ?: InboxItemPayloads.details(action.payload)?.item ?: return
        InboxMissing(applier.prefs, account).set(item, missingLabels(imports[action.importId]?.understanding, save?.facts))
        val id = Ids.parse(action.id) ?: return
        val journal = InboxChoiceJournal(applier.prefs, account)
        // "Kept for later" says nothing about where things go.
        if (!learns || save == null || choice.kind == "keep" || journal.entry(id)?.learned == true) return
        val meaning = meaningOf(action) ?: return
        val today = CivilDate.day(TripTime.localDate(clock(), zone())) ?: return
        val belongs = subjectWords(imports[action.importId]?.understanding, save.facts, "belongs")
        filing(account).record(meaning, item, choice, today, belongs)
        journal.update(id) { it.copy(learned = true) }
        learningChanged()
    }

    public fun codeLinks(): List<String> = outbox()?.codeLinks(scopeProvider()).orEmpty()

    /** The places usually chosen, the most recently used first. */
    public fun learnedRules(): List<DestinationRule> = DestinationLearning.rules(learningStore().state, today())

    /** Forgets one place and the choices behind it. */
    public fun forgetLearned(key: String) {
        val store = learningStore()
        store.save(DestinationLearning.reset(store.state, key))
        learningChanged()
    }

    /** What the weekly card has to tell. */
    public fun learnedNews(): List<DestinationRule> =
        if (destinations()) InboxLearnedCard.news(learnedRules(), learningStore().seen, today()) else emptyList()

    public fun dismissLearned() {
        learningStore().seen = InboxLearnedCard.dismissing(learnedRules(), today())
    }

    /** Where things can go now, for the names the learned places go by. */
    public suspend fun places(): List<DestinationContainer> = applier.places(scopeProvider()).containers

    // MARK: Outbox

    /** Gives each outbox item the status of its import. */
    private suspend fun reconcileOutbox(account: String) {
        val box = outbox() ?: return
        withContext(io) {
            val items = runCatching { box.items(account) }.getOrNull().orEmpty()
            if (items.isEmpty()) return@withContext
            val byItem = HashMap<String, InboxImportRow>()
            for (row in imports.values) row.itemId?.let { byItem.putIfAbsent(it.lowercase(), row) }
            for (item in items) {
                val row = item.importId?.let { imports[it.toString()] } ?: byItem[item.id.toString().lowercase()] ?: continue
                when (row.status) {
                    "duplicate", "dismissed", "undone" -> {
                        // Resolved without a filing: nothing more for this device to keep.
                        runCatching { box.remove(item.id, account) }
                    }
                    else -> {
                        val target = statusOf(row.status)
                        val importId = Ids.parse(row.id)
                        if (target == null || target == item.status || !item.status.canMove(target)) {
                            if (item.importId == null && item.status.isConfirmedByServer) {
                                runCatching { box.move(item.id, account, item.status, item.lastError, importId) }
                            }
                            continue
                        }
                        runCatching { box.move(item.id, account, target, row.lastError, importId) }
                    }
                }
            }
            runCatching { box.sweepFiled() }
        }
    }

    // MARK: Rows

    private fun statusOf(server: String): InboxStatus? =
        InboxStatus.fromServerStatus(server) ?: if (server == "ready") InboxStatus.PROCESSING else null

    private suspend fun rebuild() {
        if (scope == ClearList.GUEST_SCOPE) {
            mutable.update { it.copy(rows = emptyList(), unresolvedCount = 0) }
            return
        }
        val itself =
            filing(scope)
                .byItself.itself
                .orEmpty()
                .mapTo(HashSet()) { it.id }
        val live =
            actions.values
                .filter { it.isLive && it.accountScope == scope }
                // Listed, and undone, as what was filed without asking.
                .map { if (it.id in itself && it.state == "applied") it.copy(policy = JsonPrimitive("auto")) else it }
                .groupBy { it.importId }
                .mapValues { (_, rows) -> rows.sortedWith(compareBy({ it.ordinal ?: 0 }, { it.createdAt.orEmpty() })) }
        val items = outbox()?.let { box -> withContext(io) { runCatching { box.items(scope) }.getOrNull().orEmpty() } }.orEmpty()
        val itemsByImport = HashMap<String, InboxOutboxItem>()
        for (item in items) {
            val importId =
                item.importId?.toString() ?: imports.values.firstOrNull { it.itemId?.lowercase() == item.id.toString().lowercase() }?.id
            if (importId != null) itemsByImport[importId] = item
        }
        val built = ArrayList<Pair<String, InboxRow>>()
        for (row in imports.values) {
            val item = itemsByImport[row.id]
            built +=
                (row.capturedAt ?: row.createdAt ?: "") to
                InboxRow(
                    id = row.id.lowercase(),
                    importId = row.id,
                    outboxItemId = item?.id?.toString() ?: row.itemId,
                    kind = row.kind,
                    channel = row.channel,
                    serverStatus = row.status,
                    status = statusOf(row.status),
                    title =
                        (row.source as? JsonObject)?.get("title").string() ?: item?.title
                            ?: readTitle(row.understanding, live[row.id].orEmpty().map { it.payload }) ?: item?.fileName,
                    url = row.url ?: (row.source as? JsonObject)?.get("url").string(),
                    textPreview = row.textPreview,
                    capturedAt = row.capturedAt,
                    lastError = row.lastError,
                    original = row.original as? JsonObject,
                    actions = live[row.id].orEmpty(),
                    details = row.details,
                    originId = (row.origin as? JsonObject)?.get("id").string()?.lowercase(),
                    resolvedAt = row.resolvedAt,
                )
        }
        val known = itemsByImport.values.mapTo(HashSet()) { it.id }
        var localUnresolved = 0
        for (item in items) {
            if (item.id in known) continue
            if (item.status.isUnresolved) localUnresolved += 1
            val stamp =
                java.time.format.DateTimeFormatter.ISO_INSTANT.format(
                    item.createdAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                )
            built +=
                stamp to
                InboxRow(
                    id = item.id.toString(),
                    outboxItemId = item.id.toString(),
                    kind = item.kind.name.lowercase(),
                    channel = item.channel ?: "android_share",
                    status = item.status,
                    title = item.title ?: item.fileName,
                    url = item.url,
                    capturedAt = stamp,
                    lastError = item.lastError,
                )
        }
        val sorted = built.sortedByDescending { it.first }.map { it.second }
        mutable.update { it.copy(rows = sorted, unresolvedCount = serverUnresolved + localUnresolved) }
    }

    // MARK: Cache

    @Serializable
    private class Cache(
        val version: Int = 1,
        val cursor: String? = null,
        val unresolved: Int = 0,
        /** Absent in a V1 cache. */
        val contract: Int = 1,
        val imports: List<InboxImportRow> = emptyList(),
        val actions: List<InboxActionRow> = emptyList(),
    )

    private fun cacheFile(account: String): File {
        val safe = account.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("")
        return File(cacheDirectory, "$safe.json")
    }

    private suspend fun loadCache() {
        val cache =
            withContext(io) {
                runCatching { Json.decodeFromString<Cache>(cacheFile(scope).readText()) }.getOrNull()
            } ?: return
        if (cache.version != 1) return
        cursor = cache.cursor
        contract = cache.contract
        serverUnresolved = cache.unresolved
        for (row in cache.imports) imports[row.id] = row
        for (row in cache.actions) actions[row.id] = row.copy(accountScope = scope)
    }

    private suspend fun saveCache() {
        if (scope == ClearList.GUEST_SCOPE) return
        val cache = Cache(1, cursor, serverUnresolved, contract, imports.values.toList(), actions.values.toList())
        val file = cacheFile(scope)
        withContext(io) {
            runCatching {
                cacheDirectory.mkdirs()
                val partial = File(cacheDirectory, file.name + ".part")
                partial.writeText(Json.encodeToString(Cache.serializer(), cache))
                if (!partial.renameTo(file)) {
                    partial.copyTo(file, overwrite = true)
                    partial.delete()
                }
            }
        }
    }

    public companion object {
        private val ADDING_KINDS =
            setOf(
                "trip.add_plans",
                "receipt.create",
                "recipe.create",
                "list.add_link",
                "list.add_items",
                "expense.create",
                "bill.draft_split",
            )
        private val BOOKING_KINDS = setOf("trip.add_plans", "trip.update_plans", "trip.cancel_plans")

        private val NO_KINDS = ThingKinds("", ItemIconLibrary(""))

        /** Marks what a refresh runs (iOS `isInRefresh`). */
        private object InRefresh : AbstractCoroutineContextElement(InRefreshKey)

        private object InRefreshKey : CoroutineContext.Key<CoroutineContext.Element>

        /** Most pages one refresh will read (a runaway `more` can't loop forever). */
        public const val MAX_PAGES: Int = 50
    }
}

/** What the account lifecycle tells when an account leaves (the store drops its cache and what it kept for it). */
public fun interface InboxStateForgetter {
    public suspend fun forget(scope: String)
}

package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.ListAnswer
import com.mwbm.clearlist.core.network.ListToRead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/** What Settings shows of "Learn What My Lists Are For". */
public data class ListAboutState(
    val isOn: Boolean = false,
    val isReading: Boolean = false,
    /** The setting is being turned on or off. */
    val isChanging: Boolean = false,
    /** What `lists_status` last said; null until it is known. */
    val isAvailable: Boolean? = null,
    /** Why the last round ended early: offline, limit, paused, unavailable or failed. */
    val stopped: String? = null,
    /** Something the person should know about the switch itself. */
    val problem: Problem? = null,
    /** How many lists have words, and how many are still to be read. */
    val read: Int = 0,
    val waiting: Int = 0,
) {
    public enum class Problem { ENDED_ELSEWHERE, OFFLINE, UPDATE, UNAVAILABLE, FAILED }
}

/**
 * "Learn What My Lists Are For" (ARCHITECTURE A12, "Reading the lists themselves"; API_CONTRACT §17.9; iOS `ListAboutReader`,
 * ServicesListAbout.swift): an optional setting, off until the person turns it on. The name of each of their lists and up to
 * 12 of its item names go to the server once, a few general words come back, and they are kept on this phone with what filing
 * has learned ([FilingMemory.about]). While it is off nothing is sent. Nothing waits for it, and nothing is asked twice by itself.
 */
public class ListAboutReader(
    /** Null while nobody is signed in. */
    private val client: () -> AskClient?,
    private val scope: () -> String,
    private val places: suspend (scope: String) -> InboxPlaces,
    private val items: suspend (scope: String) -> Map<ListKey, List<ListItem>>,
    private val memory: (scope: String) -> FilingMemory,
    private val isAllowed: () -> Boolean,
    private val today: () -> Int,
    /** Language and region, "en-GB". */
    private val locale: () -> String,
    private val background: CoroutineScope,
) {
    /** Over the inbox's own lists and memory. */
    public constructor(
        store: InboxStore,
        client: () -> AskClient?,
        scope: () -> String,
        isAllowed: () -> Boolean,
        locale: () -> String,
        background: CoroutineScope,
    ) : this(
        client,
        scope,
        store.applier::places,
        store.applier::allItems,
        store::filing,
        isAllowed,
        store::learnedToday,
        locale,
        background,
    )

    /** For a tap in Settings: it goes on when the page is closed. */
    public fun launch(body: suspend ListAboutReader.() -> Unit): Job = background.launch { body() }

    private val mutable = MutableStateFlow(ListAboutState())
    public val state: StateFlow<ListAboutState> = mutable.asStateFlow()

    /** Moves when the setting is turned off, so an answer still on its way is dropped. */
    private val round = AtomicInteger()
    private val reading = AtomicBoolean()
    private val changing = AtomicBoolean()

    /** For Settings: what is on this phone, then what the server says. */
    public suspend fun load() {
        val account = scope()
        mutable.update { it.copy(problem = null) }
        refresh()
        if (!isAllowed() && !state.value.isOn || account == ClearList.GUEST_SCOPE) return
        val client = client() ?: return
        quietly {
            try {
                val status = client.listsStatus()
                if (scope() != account) return@quietly
                mutable.update { it.copy(isAvailable = status.available, stopped = it.stopped.takeIf { why -> why != OFFLINE }) }
                if (memory(account).about != null && !status.consent) endedElsewhere(account)
            } catch (_: AskFailure.Unreachable) {
                mutable.update { it.copy(stopped = OFFLINE) }
            } catch (_: AskFailure) {
                mutable.update { it.copy(isAvailable = false) }
            }
        }
    }

    /** After the notice: records the agreement, then the setting is on. */
    public suspend fun turnOn() {
        val account = scope()
        val client = client() ?: return
        if (account == ClearList.GUEST_SCOPE || !changing.compareAndSet(false, true)) return
        mutable.update { it.copy(isChanging = true, problem = null) }
        try {
            quietly {
                try {
                    val status = client.listsConsent(NOTICE_VERSION)
                    if (!status.available || !status.consent) throw AskFailure.Unavailable
                    if (scope() == account) memory(account).setAbout(on = true)
                } catch (failure: AskFailure) {
                    val problem =
                        when (failure) {
                            AskFailure.Unreachable -> ListAboutState.Problem.OFFLINE
                            AskFailure.Rejected -> ListAboutState.Problem.UPDATE
                            AskFailure.Unavailable -> ListAboutState.Problem.UNAVAILABLE
                            else -> ListAboutState.Problem.FAILED
                        }
                    mutable.update { it.copy(problem = problem) }
                }
            }
        } finally {
            doneChanging()
        }
        refresh()
    }

    /** Every word goes at once; then the server hears that the agreement is withdrawn, now or when it can be reached. */
    public suspend fun turnOff() {
        val account = scope()
        val memory = memory(account)
        if (memory.about == null) return
        round.incrementAndGet()
        memory.setAbout(on = false, withdraws = true)
        mutable.update { it.copy(problem = null) }
        refresh()
        withdraw(memory)
    }

    private suspend fun withdraw(memory: FilingMemory) {
        val client = client() ?: return
        if (!changing.compareAndSet(false, true)) return
        mutable.update { it.copy(isChanging = true) }
        try {
            quietly {
                try {
                    if (!client.listsConsent(null).consent && memory.withdrawsAbout) memory.setAbout(on = false)
                } catch (_: AskFailure) {
                    // Tried again when the app next opens.
                }
            }
        } finally {
            doneChanging()
        }
    }

    private fun doneChanging() {
        changing.set(false)
        mutable.update { it.copy(isChanging = false) }
    }

    /**
     * Reads what is still to be read, [BATCH] lists at a time. The first refusal ends the round, and nothing more is asked by
     * itself that day ([byHand]: the person's own tap may).
     */
    public suspend fun run(byHand: Boolean = false) {
        val account = scope()
        refresh()
        if (account == ClearList.GUEST_SCOPE || reading.get()) return
        val memory = memory(account)
        if (memory.withdrawsAbout) withdraw(memory)
        val about = memory.about ?: return
        val day = today()
        if (!isAllowed() || !byHand && about.stopped?.day == day) return
        val client = client() ?: return
        val pending = toRead(places(account), items(account), about, if (byHand) ANY_DAY else day)
        if (pending.isEmpty()) {
            if (about.stopped != null) memory.changeAbout { it.copy(stopped = null) }
            return refresh()
        }
        if (!reading.compareAndSet(false, true)) return
        val round = round.get()
        mutable.update { it.copy(isReading = true, stopped = null) }
        try {
            for (lists in pending.chunked(BATCH)) {
                val answers =
                    try {
                        client.lists(lists, locale())
                    } catch (e: CancellationException) {
                        // The account changed under the call: nothing of it is kept.
                        currentCoroutineContext().ensureActive()
                        return
                    } catch (failure: AskFailure) {
                        if (isCurrent(account, round)) stop(failure, lists, account)
                        return
                    }
                // Signed out, another account, or turned off meanwhile: the answer isn't kept.
                if (!isCurrent(account, round)) return
                keep(answers, lists, memory)
            }
        } finally {
            reading.set(false)
            mutable.update { it.copy(isReading = false) }
            refresh()
        }
    }

    private fun isCurrent(
        account: String,
        round: Int,
    ): Boolean = this.round.get() == round && scope() == account && memory(account).about != null

    private fun keep(
        answers: Map<String, ListAnswer>,
        lists: List<ListToRead>,
        memory: FilingMemory,
    ) {
        val day = today()
        memory.changeAbout { about ->
            lists
                .fold(about) { kept, list ->
                    val answer = answers[list.id]
                    kept.record(list.id, list.name, answer?.words, answer?.isMissing ?: true, day)
                }.copy(stopped = null)
        }
    }

    private suspend fun stop(
        failure: AskFailure,
        lists: List<ListToRead>,
        account: String,
    ) {
        val reason =
            when (failure) {
                is AskFailure.ConsentRequired -> return endedElsewhere(account)
                // Nothing was asked: it may try when the app is next opened.
                AskFailure.Unreachable -> return mutable.update { it.copy(stopped = OFFLINE) }
                AskFailure.LimitReached -> "limit"
                AskFailure.Paused, is AskFailure.RateLimited -> "paused"
                AskFailure.Unavailable -> "unavailable"
                AskFailure.SignedOut, AskFailure.AccountUnavailable, AskFailure.InProgress -> "failed"
                else -> {
                    // These lists may be the reason, so it counts as one of their readings.
                    keep(emptyMap(), lists, memory(account))
                    "failed"
                }
            }
        memory(account).changeAbout { it.copy(stopped = ListsAbout.Stop(reason, today())) }
    }

    /** The person withdrew it on another device, or the notice has changed: it is off here too. */
    private suspend fun endedElsewhere(account: String) {
        round.incrementAndGet()
        memory(account).setAbout(on = false)
        refresh()
        mutable.update { it.copy(problem = ListAboutState.Problem.ENDED_ELSEWHERE) }
    }

    private suspend fun refresh() {
        val account = scope()
        val about = memory(account).about
        if (about == null) return mutable.update { it.copy(isOn = false, stopped = null, read = 0, waiting = 0) }
        val waiting = toRead(places(account), items(account), about, ANY_DAY).size
        mutable.update {
            it.copy(
                isOn = true,
                stopped = if (it.stopped == OFFLINE) OFFLINE else about.stopped?.reason,
                read = about.lists.values.count { entry -> entry.words.isNotEmpty() },
                waiting = waiting,
            )
        }
    }

    /** A call that ended because the account changed says nothing; one the caller cancelled still ends the caller. */
    private suspend fun quietly(body: suspend () -> Unit) {
        try {
            body()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    public companion object {
        /** The version of the notice in `strings_list_about.xml`. The server refuses an agreement to another one. */
        public const val NOTICE_VERSION: Int = 1
        public const val BATCH: Int = 10
        private const val OFFLINE = "offline"
        private const val ANY_DAY = Int.MIN_VALUE

        /**
         * The lists still to be read. Never one kept only on this phone or "Kept for later", an archived or viewed one, a
         * template, a group or a stop of a trip; nor an empty one whose purpose the person wrote.
         */
        internal fun toRead(
            places: InboxPlaces,
            items: Map<ListKey, List<ListItem>>,
            about: ListsAbout,
            today: Int,
        ): List<ListToRead> {
            val kept = keptListId(places.scope).toString()
            val ids =
                DestinationSuggest
                    .eligible(places.containers)
                    .filter { it.kind != "group" && it.id != kept }
                    .map { it.id }
                    .toSet()
            val seen = HashSet<UUID>()
            return places.lists.mapNotNull { list ->
                val id = list.id.toString()
                val isAsked = id in ids && list.isVisible(places.scope) && about.wants(id, list.name, today)
                if (!isAsked || !seen.add(list.id)) return@mapNotNull null
                if (list.isSharedRemotely) return@mapNotNull ListToRead(id, list.name)
                if (!list.isEligibleForBackup(places.scope)) return@mapNotNull null
                val names =
                    items[list.key]
                        .orEmpty()
                        .sortedByDescending { it.createdAt }
                        .take(ListToRead.MAX_ITEMS)
                        .map { it.name }
                if (names.isEmpty() && !list.purpose.isNullOrEmpty()) return@mapNotNull null
                ListToRead(id, list.name, ListToRead.Own(list.listType.raw, names))
            }
        }
    }
}

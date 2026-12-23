package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.ListLock
import com.mwbm.clearlist.core.featureslogic.ListLockReason
import com.mwbm.clearlist.core.featureslogic.ListMatter
import com.mwbm.clearlist.core.featureslogic.ListMenu
import com.mwbm.clearlist.core.featureslogic.PurposeItem
import com.mwbm.clearlist.core.featureslogic.ReadingChoice
import com.mwbm.clearlist.core.featureslogic.SensitiveWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.ListAnswer
import com.mwbm.clearlist.core.network.ListToRead
import com.mwbm.clearlist.core.network.MenuList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** A list and its lock, while the switch is on. [automatic]: why it is private by itself, whatever the person chose. */
public data class AiList(
    val id: String,
    val name: String,
    val lock: ListLock,
    val automatic: ListLockReason? = null,
)

/** What the screens show of "Let the AI See My Lists". */
public data class ListAboutState(
    /** The switch: the AI may see the lists that aren't private. */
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
    /** While the switch is on: every list and its lock, by name. */
    val lists: List<AiList> = emptyList(),
    /** A change to what the server holds hasn't reached it. */
    val isUnsaved: Boolean = false,
    /** The one suggestion to turn it on is waiting to be shown. */
    val isOfferDue: Boolean = false,
    /** Agreed, and the step that chooses what stays private isn't done: no list has been sent. */
    val isReviewDue: Boolean = false,
) {
    /** The lists shown as private; none while the switch is off. */
    public val privateIds: Set<String> get() = lists.filter { it.lock.isOn }.mapTo(HashSet()) { it.id }

    public enum class Problem { ENDED_ELSEWHERE, REPLACED, OFFLINE, UPDATE, UNAVAILABLE, FAILED }
}

/**
 * Lists the AI may see (ClearList V2 A13, docs/clearlist-v2/AI_LISTS.md; API_CONTRACT §20; iOS `ListAboutReader`,
 * ServicesListAbout.swift): one switch, off until the person agrees to the notice. It lets the server keep a menu of the
 * lists that aren't private, and reads each of those once, at three items, for a few general words kept on this phone
 * ([FilingMemory.about]). A private list goes in neither. While it is off nothing is sent, and nothing waits for it.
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

    /**
     * Keeps what the screens show, and what the server holds, in step with [changes] to the lists: shown at once, sent after
     * a quiet moment, so that several changes are one call.
     */
    public fun follow(changes: Flow<*>): Job =
        background.launch {
            changes.collectLatest {
                refresh()
                delay(QUIET)
                // Its own job: a change meanwhile starts the next wait, and ends no call.
                background.launch { run() }
            }
        }

    private val mutable = MutableStateFlow(ListAboutState())
    public val state: StateFlow<ListAboutState> = mutable.asStateFlow()

    /** Moves when the setting is turned off, so an answer still on its way is dropped. */
    private val round = AtomicInteger()
    private val reading = AtomicBoolean()
    private val changing = AtomicBoolean()
    private val syncing = Mutex()

    @Volatile private var syncsAgain = false

    /** For Settings: what is on this phone, then what the server says. */
    public suspend fun load() {
        val account = scope()
        mutable.update { it.copy(problem = null) }
        dropOldAgreement(account)
        refresh()
        if (!isAllowed() && !state.value.isOn || account == ClearList.GUEST_SCOPE) return
        val client = client() ?: return
        val memory = memory(account)
        if (memory.withdrawsAbout) withdraw(memory)
        quietly {
            try {
                val status = client.listsStatus()
                if (scope() != account) return@quietly
                val isAvailable = status.available && status.consentVersion == NOTICE_VERSION
                mutable.update { it.copy(isAvailable = isAvailable, stopped = it.stopped.takeIf { why -> why != OFFLINE }) }
                keepLocks(memory, status.locks)
                if (memory.ai?.isOn != true) return@quietly
                if ((status.agreed ?: 0) < NOTICE_VERSION) return@quietly endedElsewhere(account)
                memory.changeAi { it.copy(hasMenu = status.menu) }
            } catch (_: AskFailure.Unreachable) {
                mutable.update { it.copy(stopped = OFFLINE) }
            } catch (_: AskFailure) {
                mutable.update { it.copy(isAvailable = false) }
            }
        }
        refresh()
    }

    /** The account's locks, for Ask: read with the other calls it makes, and kept with the switch off too. */
    public suspend fun readLocks(client: AskClient) {
        val account = scope()
        if (account == ClearList.GUEST_SCOPE) return
        quietly {
            try {
                val status = client.listsStatus()
                if (scope() != account) return@quietly
                keepLocks(memory(account), status.locks)
                refresh()
            } catch (_: AskFailure) {
                // What is kept here stands.
            }
        }
    }

    private fun keepLocks(
        memory: FilingMemory,
        locks: Map<String, String>?,
    ) {
        memory.changeAi { it.copy(saved = locks ?: it.saved, locksRead = true) }
    }

    /** Whether this phone knows which lists the account keeps private. A guest has no account to keep any. */
    public fun locksKnown(): Boolean {
        val account = scope()
        if (account == ClearList.GUEST_SCOPE) return true
        val access = memory(account).ai ?: return false
        return access.isOn || access.locksRead || access.saved.isNotEmpty()
    }

    /** Words a reading made under the earlier agreement, which the switch replaces. */
    private fun dropOldAgreement(account: String) {
        val memory = memory(account)
        if (memory.ai?.isOn == true || memory.about == null) return
        memory.setAbout(on = false, withdraws = true)
        mutable.update { it.copy(problem = ListAboutState.Problem.REPLACED) }
    }

    /** The app came to the front. */
    public suspend fun comeForward() {
        val memory = memory(scope())
        if (memory.ai?.offer == null && memory.about == null && !memory.withdrawsAbout) return refresh()
        load()
        run()
    }

    /** After the notice: records the agreement, then the switch is on. */
    public suspend fun turnOn() {
        val account = scope()
        val client = client() ?: return
        if (account == ClearList.GUEST_SCOPE || !changing.compareAndSet(false, true)) return
        mutable.update { it.copy(isChanging = true, problem = null) }
        try {
            quietly {
                try {
                    val status = client.listsConsent(NOTICE_VERSION)
                    if (!status.available || (status.agreed ?: 0) < NOTICE_VERSION) throw AskFailure.Unavailable
                    if (scope() != account) return@quietly
                    val memory = memory(account)
                    memory.changeAi {
                        it.copy(
                            isOn = true,
                            sent = null,
                            offer = DONE,
                            isReviewDue = true,
                            hasMenu = status.menu,
                            saved = status.locks ?: it.saved,
                            locksRead = true,
                        )
                    }
                    memory.setAbout(on = true)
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

    /** Done on the step after agreeing: the menu goes, and the lists are read. */
    public suspend fun finishReview() {
        val memory = memory(scope())
        if (memory.ai?.isOn != true) return
        memory.changeAi { it.copy(isReviewDue = false) }
        refresh()
        run()
    }

    /** Every word goes at once; then the server hears that the agreement is withdrawn, now or when it can be reached. */
    public suspend fun turnOff() {
        val account = scope()
        val memory = memory(account)
        if (memory.ai?.isOn != true && memory.about == null) return
        round.incrementAndGet()
        memory.changeAi { it.copy(isOn = false, sent = null) }
        memory.setAbout(on = false, withdraws = true)
        mutable.update { it.copy(problem = null, stopped = null) }
        refresh()
        withdraw(memory)
    }

    /** "Delete Smart Inbox Data": the switch goes off, and every local copy goes. */
    public suspend fun forget() {
        turnOff()
        val memory = memory(scope())
        if (memory.ai != null) memory.removeAi()
        refresh()
    }

    // Private lists

    /** The lists nothing of which goes by itself (Ask ClearList). With the switch off, only those the person locked. */
    public suspend fun leftOutIds(): Set<String> {
        val account = scope()
        val known = Known(memory(account))
        if (!known.access.isOn) {
            val locks = known.access.saved.entries + known.access.pending.entries
            return locks.filter { it.value == ListLock.PRIVATE }.mapTo(HashSet()) { it.key }
        }
        val places = places(account)
        val items = items(account)
        return places.lists
            .filter { lockOf(it, places, items, known).isLeftOut }
            .mapTo(HashSet()) { it.id.toString() }
    }

    /** The person's tap on a list's lock. It shows as on once the server has it. */
    public suspend fun setPrivate(
        id: String,
        locked: Boolean,
    ) {
        val account = scope()
        val memory = memory(account)
        val access = memory.ai?.takeIf { it.isOn } ?: return
        val places = places(account)
        val list = readable(places).firstOrNull { it.first == id }?.second ?: return
        if (!list.isSharedRemotely && !list.isEligibleForBackup(places.scope)) return
        val why = automatic(list, items(account), Known(memory))
        val change = ListLock.state(locked, why == ListLockReason.SHARED, why == ListLockReason.SENSITIVE)
        memory.changeAi {
            it.copy(
                pending = it.pending + (id to change),
                renamed = it.renamed - id,
                openedAs = if (change == ListLock.OPEN) it.openedAs + (id to list.name) else it.openedAs - id,
            )
        }
        refresh()
        sync()
    }

    /** Sends the locks still to be saved, then the menu if it has changed. */
    public suspend fun sync() {
        if (!syncing.tryLock()) {
            syncsAgain = true
            return
        }
        try {
            do {
                syncsAgain = false
                if (!syncOnce()) break
            } while (syncsAgain)
        } finally {
            syncing.unlock()
        }
        refresh()
    }

    /**
     * An unlocked shared list whose name is no longer the one it was unlocked under goes back to automatic, and the server
     * is told as of any other change. One unlocked on another device is taken under the name it has when first seen here.
     */
    private suspend fun checkNames(account: String) {
        val memory = memory(account)
        val access = memory.ai?.takeIf { it.isOn && account != ClearList.GUEST_SCOPE } ?: return
        val lists = readable(places(account)).filter { (id, _) -> (access.pending[id] ?: access.saved[id]) == ListLock.OPEN }
        for ((id, list) in lists) {
            memory.changeAi {
                when {
                    list.isSharedRemotely && it.isRenamed(id, list.name) ->
                        it.copy(renamed = it.renamed + id, openedAs = it.openedAs - id, pending = it.pending + (id to ListLock.AUTO))
                    id !in it.openedAs && id !in it.renamed -> it.copy(openedAs = it.openedAs + (id to list.name))
                    else -> it
                }
            }
        }
    }

    /** False: nothing more is to be tried now. */
    private suspend fun syncOnce(): Boolean {
        val account = scope()
        checkNames(account)
        val memory = memory(account)
        val access = memory.ai?.takeIf { it.isOn } ?: return false
        if (account == ClearList.GUEST_SCOPE || !isAllowed()) return false
        val client = client() ?: return false
        val round = round.get()

        fun stillOn() = this.round.get() == round && scope() == account && memory(account).ai?.isOn == true
        var saved = false
        quietly {
            try {
                if (access.pending.isNotEmpty()) {
                    val locks = client.listsPrivate(access.pending)
                    if (!stillOn()) return@quietly
                    // A tap made meanwhile is still to be saved.
                    memory.changeAi {
                        it.copy(saved = locks, pending = it.pending.filterNot { (id, state) -> access.pending[id] == state })
                    }
                }
                // Until Done, only the locks: nothing of any list.
                if (memory.ai?.isReviewDue == true) {
                    mutable.update { it.copy(isUnsaved = false) }
                    saved = true
                    return@quietly
                }
                val menu = menu(places(account), items(account), memory)
                // Which lists and what of them, whatever their order: using a list isn't a reason to send it again.
                val text = menu.sortedBy { it.id }.joinToString("\n")
                val held = memory.ai ?: return@quietly
                val day = today()
                val isOld = held.sentDay?.let { day - it >= MenuList.RESEND_AFTER_DAYS } ?: false
                if (held.hasMenu != false && (text != held.sent || isOld) && !(menu.isEmpty() && held.sent == null)) {
                    val leftOut = client.listsMenu(menu)
                    if (!stillOn()) return@quietly
                    val back = leftOut.filterValues { it == "shared" || it == "sensitive" }
                    memory.changeAi { it.copy(sent = text, sentDay = day, heldBack = it.heldBack + back) }
                }
                mutable.update { it.copy(isUnsaved = false) }
                saved = true
            } catch (failure: AskFailure) {
                if (!stillOn()) return@quietly
                if (failure is AskFailure.ConsentRequired) {
                    endedElsewhere(account)
                } else {
                    mutable.update { it.copy(isUnsaved = true) }
                }
            }
        }
        return saved
    }

    // The one suggestion

    /** A capture for which no list was offered, or the person chose one that wasn't. */
    public fun noteMiss() {
        val account = scope()
        val memory = memory(account)
        if (account == ClearList.GUEST_SCOPE || !isAllowed() || memory.ai?.isOn == true || memory.ai?.offer != null) return
        memory.changeAi { it.copy(offer = DUE) }
        mutable.update { it.copy(isOfferDue = true) }
    }

    /** Where the suggestion is due: asks the server whether there is anything to offer. */
    public suspend fun checkOffer() {
        refresh()
        if (state.value.isOfferDue && state.value.isAvailable == null) load()
    }

    public suspend fun dismissOffer() {
        memory(scope()).changeAi { it.copy(offer = DONE) }
        refresh()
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
     * Reads what is still to be read, then brings the server's locks and menu up to date.
     */
    public suspend fun run(byHand: Boolean = false) {
        val account = scope()
        refresh()
        if (account == ClearList.GUEST_SCOPE) return
        val memory = memory(account)
        if (memory.withdrawsAbout) withdraw(memory)
        read(account, byHand)
        sync()
    }

    /**
     * [BATCH] lists at a time. The first refusal ends the round, and nothing more is asked by itself that day ([byHand]:
     * the person's own tap may).
     */
    private suspend fun read(
        account: String,
        byHand: Boolean,
    ) {
        val memory = memory(account)
        if (reading.get() || memory.ai?.isOn != true || memory.ai?.isReviewDue == true) return
        val about = memory.about ?: return
        val day = today()
        if (!isAllowed() || !byHand && about.stopped?.day == day) return
        val client = client() ?: return
        val pending = toRead(places(account), items(account), Known(memory), if (byHand) ANY_DAY else day)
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
        memory(account).changeAi { it.copy(isOn = false, sent = null) }
        memory(account).setAbout(on = false)
        refresh()
        mutable.update { it.copy(problem = ListAboutState.Problem.ENDED_ELSEWHERE) }
    }

    /** What is on this phone, as it is now. Nothing is sent. */
    public suspend fun refresh() {
        val account = scope()
        checkNames(account)
        val memory = memory(account)
        val about = memory.about
        val access = memory.ai?.takeIf { it.isOn && account != ClearList.GUEST_SCOPE }
        val isOfferDue = memory.ai?.offer == DUE && access == null
        if (access == null) {
            return mutable.update {
                it.copy(
                    isOn = false,
                    stopped = it.stopped.takeIf { why -> why == OFFLINE },
                    read = 0,
                    waiting = 0,
                    lists = emptyList(),
                    isUnsaved = false,
                    isOfferDue = isOfferDue,
                    isReviewDue = false,
                )
            }
        }
        val places = places(account)
        val items = items(account)
        val known = Known(memory)
        // Nothing is waiting to be read while the person is still choosing.
        val waiting = if (access.isReviewDue) 0 else toRead(places, items, known, ANY_DAY).size
        mutable.update { current ->
            val lists =
                readable(places)
                    .map { (id, list) ->
                        val lock = lockOf(list, places, items, known)
                        // Not while it is on its way: only once it didn't get there.
                        AiList(
                            id,
                            list.name,
                            lock.copy(isUnsaved = lock.isUnsaved && current.isUnsaved),
                            automatic(list, items, known),
                        )
                    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            current.copy(
                isOn = true,
                stopped = if (current.stopped == OFFLINE) OFFLINE else about?.stopped?.reason,
                read = about?.lists?.values?.count { it.words.isNotEmpty() } ?: 0,
                waiting = waiting,
                lists = lists,
                isOfferDue = false,
                isReviewDue = access.isReviewDue,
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
        public const val NOTICE_VERSION: Int = 2
        public const val BATCH: Int = 10
        private const val OFFLINE = "offline"
        private const val ANY_DAY = Int.MIN_VALUE
        private const val DUE = "due"
        private const val DONE = "done"

        /** A list is described once it has this many items, ticked ones too. */
        private const val DESCRIBE_AT = 3

        /** How long nothing has changed before anything is sent. */
        private val QUIET = 5.seconds

        /**
         * The lists a capture can be filed to, each once: never "Kept for later", an archived or viewed one, a template, a
         * group or a stop of a trip.
         */
        private fun readable(places: InboxPlaces): List<Pair<String, ClearList>> {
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
                (id to list).takeIf { id in ids && list.isVisible(places.scope) && seen.add(list.id) }
            }
        }

        /** What this phone keeps that a list's lock and its menu entry are worked out from, read once. */
        internal class Known(
            memory: FilingMemory,
        ) {
            val access = memory.ai ?: AiListState()
            val about = memory.about
            val keptUnder = memory.keptUnder
        }

        /** What filing has taught of a list: what the things chosen for it were to be kept under. */
        private fun learnedWords(
            list: ClearList,
            items: Map<ListKey, List<ListItem>>,
            known: Known,
        ): List<String> =
            items[list.key]
                .orEmpty()
                .flatMap { item -> listOfNotNull(item.id, item.sameItemId).flatMap { known.keptUnder[it.toString()].orEmpty() } }
                .sorted()

        /** Why a list is private by itself: by this phone's look, or because the server left it out of the menu. */
        private fun automatic(
            list: ClearList,
            items: Map<ListKey, List<ListItem>>,
            known: Known,
        ): ListLockReason? {
            val held = known.access.heldBack[list.id.toString()]
            return when {
                list.isSharedRemotely || held == "shared" -> ListLockReason.SHARED
                held == "sensitive" || looksSensitive(list, items, known) -> ListLockReason.SENSITIVE
                else -> null
            }
        }

        /** By its name, read with its words, as the server reads it; and by the captures' own check over what is on it. */
        private fun looksSensitive(
            list: ClearList,
            items: Map<ListKey, List<ListItem>>,
            known: Known,
        ): Boolean {
            val said = known.about?.words(list.id.toString(), list.name).orEmpty()
            val words = (listOf(list.purpose.orEmpty()) + said + learnedWords(list, items, known)).filter { it.isNotEmpty() }
            val written = listOf(list.name, list.purpose.orEmpty()) + items[list.key].orEmpty().map { it.name }
            return ListMatter.isHeld(list.name, words) || SensitiveWords.isHeld(written.joinToString("\n"))
        }

        internal fun lockOf(
            list: ClearList,
            places: InboxPlaces,
            items: Map<ListKey, List<ListItem>>,
            known: Known,
        ): ListLock {
            val why = automatic(list, items, known)
            val id = list.id.toString()
            return ListLock.of(
                onlyHere = !list.isSharedRemotely && !list.isEligibleForBackup(places.scope),
                shared = why == ListLockReason.SHARED,
                sensitive = why == ListLockReason.SENSITIVE,
                saved = known.access.saved[id],
                pending = known.access.pending[id],
                renamed = known.access.isRenamed(id, list.name),
            )
        }

        /** The lists still to be read by the server: not private, with [DESCRIBE_AT] things on them or more. */
        internal fun toRead(
            places: InboxPlaces,
            items: Map<ListKey, List<ListItem>>,
            known: Known,
            today: Int,
        ): List<ListToRead> {
            val about = known.about ?: return emptyList()
            return readable(places).mapNotNull { (id, list) ->
                val written = items[list.key].orEmpty()
                val isAsked =
                    written.size >= DESCRIBE_AT &&
                        about.wants(id, list.name, today) &&
                        !lockOf(list, places, items, known).isLeftOut
                if (!isAsked) return@mapNotNull null
                if (list.isSharedRemotely) return@mapNotNull ListToRead(id, list.name)
                val names = written.sortedByDescending { it.createdAt }.take(ListToRead.MAX_ITEMS).map { it.name }
                ListToRead(id, list.name, ListToRead.Own(list.listType.raw, names))
            }
        }

        /**
         * Which list a reading said its subject fits, as filing may use it (API_CONTRACT §20.6): null with the switch off, and only
         * of lists that are still here, can be added to and aren't private now.
         */
        internal fun choice(
            said: JsonElement?,
            places: InboxPlaces,
            items: Map<ListKey, List<ListItem>>,
            memory: FilingMemory,
        ): ReadingChoice? {
            val known = Known(memory)
            val told = (said as? JsonObject)?.takeIf { known.access.isOn } ?: return null

            fun text(json: JsonElement?) = (json as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()
            val fit = text(told["fit"]) ?: return null
            val open = readable(places).filterNot { (_, list) -> lockOf(list, places, items, known).isLeftOut }.map { it.first }
            return ReadingChoice(text(told["list"]), (told["also"] as? JsonArray).orEmpty().mapNotNull(::text), fit, open)
        }

        /** The menu: what the server is to hold of each list that isn't private. Never an item's name. */
        internal fun menu(
            places: InboxPlaces,
            items: Map<ListKey, List<ListItem>>,
            memory: FilingMemory,
        ): List<MenuList> {
            val known = Known(memory)
            return readable(places)
                .filterNot { (_, list) -> lockOf(list, places, items, known).isLeftOut }
                .sortedByDescending { it.second.updatedAt }
                .take(MenuList.MAX_LISTS)
                .map { (id, list) ->
                    val placed =
                        items[list.key].orEmpty().sortedByDescending { it.createdAt }.map { item ->
                            val under = listOfNotNull(item.id, item.sameItemId).firstNotNullOfOrNull { known.keptUnder[it.toString()] }
                            PurposeItem(item.name, chosen = under != null, belongs = under.orEmpty())
                        }
                    val said = known.about?.words(id, list.name).orEmpty()
                    MenuList(
                        id,
                        list.name,
                        list.listType.raw.takeIf { it in MenuList.KINDS } ?: "general",
                        ListMenu.words(list.name, list.purpose, said, placed, Locale.getDefault().language),
                        list.isSharedRemotely,
                    )
                }
        }
    }
}

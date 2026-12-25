package com.mwbm.clearlist.feature.cooking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.data.cooking.CookingRefused
import com.mwbm.clearlist.core.data.cooking.CookingSnapshot
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookRefusal
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ListShareMember
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** A shared project's people, as cooking names them (iOS `CookingPeople`). */
internal object CookingPeople {
    /** Lowercase id to name; a member without one reads "Someone". */
    fun names(members: List<ListShareMember>): Map<String, String> =
        members.mapNotNull { m -> m.displayName?.takeIf { it.isNotEmpty() }?.let { m.userId.lowercase() to it } }.toMap()

    /** Who can edit, this person first. */
    fun cooks(
        members: List<ListShareMember>,
        me: String,
    ): List<String> {
        val mine = me.lowercase()
        val others =
            members
                .filter { it.role == "owner" || it.role == "editor" }
                .map { it.userId.lowercase() }
                .filter { it != mine }
        return (listOf(mine) + others.distinct().sorted()).take(CookPlan.MAX_COOKS)
    }
}

/** What the cooking screens are open with: the dishes, the project and what the person has answered on the way in. */
internal data class CookingEntryState(
    val requestId: UUID? = null,
    /** The dishes asked for. */
    val asked: List<CookingDish> = emptyList(),
    /** The dishes under review: those asked for, or the one chosen, with the answers given for this time only. */
    val dishes: List<CookingDish> = emptyList(),
    /** The project, when it is one several people cook from. */
    val plan: ClearList? = null,
    val isJoining: Boolean = false,
    /** Why joining or starting failed. */
    val refusal: CookRefusal? = null,
    val isStarting: Boolean = false,
    /** Null: the suggested time, which follows the plan. */
    val serveAt: Long? = null,
    val equipment: Map<String, Int> = emptyMap(),
    /** When the review opened, on the phone's clock. */
    val opened: Long = 0,
    /** A serving time was asked for, so the schedule comes first. */
    val atSetTime: Boolean = false,
) {
    /** Cooking for a set time, or together, is planned first; anything else goes straight to the first step. */
    val needsPlan: Boolean get() = atSetTime || plan != null
}

/** The cooking screens' reads and writes; the session itself is the [CookingEngine]'s. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
public class CookingViewModel
    @Inject
    constructor(
        private val engine: CookingEngine,
        private val store: ListStore,
        private val sync: SharedListSyncEngine,
        private val auth: AuthClient,
    ) : ViewModel() {
        internal val cooking: StateFlow<CookingSnapshot> get() = engine.snapshot

        internal var entry: CookingEntryState by mutableStateOf(CookingEntryState())
            private set

        /** This account's recipes only. */
        internal val recipes: StateFlow<List<Recipe>?> =
            auth.account
                .flatMapLatest { store.recipes(it.lease.scope) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBED_MILLIS), null)

        /** The members of the project being cooked for. */
        internal fun members(projectId: UUID): Flow<List<ListShareMember>> = sync.membersOf(projectId)

        /** A tap on the session touches the project's row: read it again. */
        internal fun rowChanges(projectId: UUID): Flow<UUID> = sync.listRowChanges.filter { it == projectId }

        internal val now: Long get() = engine.now

        internal val me: String? get() = auth.currentUserId?.lowercase()

        /** This account's copy of the list; never another's. */
        private suspend fun list(id: UUID): ClearList? {
            val copies = store.copies(id)
            return copies.firstOrNull { it.sharedAccountScope == auth.accountScope }
                ?: copies.firstOrNull { it.sharedAccountScope == null }
        }

        private fun members(list: ClearList): List<ListShareMember> = sync.members.value[list.id].orEmpty()

        internal suspend fun open(request: CookingRequest) {
            if (request.id == entry.requestId) return
            entry =
                CookingEntryState(request.id, request.dishes, request.dishes, opened = engine.wall, atSetTime = request.atSetTime)
            engine.restore()
            val list =
                request.planId
                    ?.let { list(it) }
                    ?.takeIf { it.isSharedRemotely && it.shareRole != ShareRole.REVOKED && auth.isAuthenticated }
            if (list == null) {
                again()
                return
            }
            entry = entry.copy(plan = list)
            val me = me ?: return
            if (engine.state != null) {
                refreshMembers(list.id)
                return
            }
            entry = entry.copy(isJoining = true)
            refreshMembers(list.id)
            try {
                engine.join(list.id, me, CookingPeople.names(members(list)), canTap = !list.isSharedViewer)
            } catch (refused: CookingRefused) {
                entry = entry.copy(refusal = refused.refusal)
            } finally {
                entry = entry.copy(isJoining = false)
            }
        }

        /** Straight to the first step of what was asked for, when nothing is cooking and nothing is to be planned. */
        internal fun again() {
            if (engine.state == null && entry.dishes.isNotEmpty() && !entry.needsPlan) {
                engine.startAlone(CookPayload.stepByStep(entry.dishes))
            }
        }

        /** From the steps to a schedule that ends at a serving time. */
        internal fun planForTime() {
            entry = entry.copy(atSetTime = true)
            engine.leave()
        }

        private suspend fun refreshMembers(listId: UUID) {
            try {
                sync.refreshMembers(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline: the people already known.
            }
        }

        internal fun choose(recipe: Recipe) {
            val dish = CookingDish.of(recipe) ?: return
            engine.startAlone(CookPayload.stepByStep(listOf(dish)))
        }

        internal fun answer(
            dish: Int,
            document: com.mwbm.clearlist.core.featureslogic.RecipeDocument,
        ) {
            entry = entry.copy(dishes = entry.dishes.mapIndexed { i, d -> if (i == dish) d.copy(document = document) else d })
        }

        internal fun serveAt(time: Long) {
            entry = entry.copy(serveAt = time)
        }

        internal fun equipment(
            name: String,
            count: Int,
        ) {
            entry = entry.copy(equipment = entry.equipment + (name to count))
        }

        /** Who would cook: everyone who can edit a shared project, else this phone's person. */
        internal fun cooks(members: List<ListShareMember>): List<String> {
            val me = me
            return if (entry.plan == null || me == null) listOf(CookingEngine.ALONE) else CookingPeople.cooks(members, me)
        }

        /** [together] on the shared project, else on this phone. [suggested]: the serving time was never picked. */
        internal fun start(
            payload: CookPayload,
            together: Boolean,
            suggested: Boolean,
        ) {
            engine.restore()
            // A suggested time that has passed while the plan was read.
            val served = if (suggested) payload.copy(serveAt = maxOf(payload.serveAt, engine.wall)) else payload
            val plan = entry.plan
            val me = me
            if (!together || plan == null || me == null) {
                engine.startAlone(served)
                return
            }
            if (entry.isStarting) return
            entry = entry.copy(isStarting = true, refusal = null)
            viewModelScope.launch {
                try {
                    val people = members(plan)
                    engine.startTogether(served, plan.id, me, CookingPeople.cooks(people, me), CookingPeople.names(people))
                } catch (refused: CookingRefused) {
                    entry = entry.copy(refusal = refused.refusal)
                } finally {
                    entry = entry.copy(isStarting = false)
                }
            }
        }

        /** True when it set a timer going. */
        internal fun tap(
            kind: CookPlan.EventKind,
            step: String,
        ): Boolean = engine.tap(kind, step)

        internal fun setTimer(
            step: String,
            minutes: Int,
        ) {
            engine.setTimer(step, minutes)
        }

        /** True when it set a timer going. */
        internal fun restart(
            step: String,
            minutes: Int,
        ): Boolean = engine.restart(step, minutes)

        internal fun show(step: String) {
            engine.show(step)
        }

        /** A timer ran out with the screen open: say it now, whatever its alarm's window. */
        internal fun ranOut() {
            engine.arm()
        }

        internal fun setServingTime(time: Long) {
            engine.setServingTime(time)
        }

        internal fun dismissNotice() {
            engine.dismissNotice()
        }

        internal fun end(ended: () -> Unit) {
            viewModelScope.launch { if (engine.end()) ended() }
        }

        internal fun leave() {
            engine.leave()
        }

        /** The names and this person's role as the list has them, then what is queued and what others did. */
        internal suspend fun refresh(projectId: UUID) {
            val list = list(projectId)
            if (list != null) engine.update(CookingPeople.names(members(list)), canTap = !list.isSharedViewer)
            engine.sync().join()
        }

        /** The list's own realtime channel, as its screen holds it; returns what ends it. */
        internal suspend fun follow(projectId: UUID): () -> Unit {
            val list = list(projectId)?.takeIf { it.isSharedRemotely } ?: return {}
            sync.subscribe(list)
            viewModelScope.launch { refreshMembers(projectId) }
            return { sync.unsubscribe(projectId) }
        }

        private companion object {
            const val SUBSCRIBED_MILLIS = 5_000L
        }
    }

/** The session as the bar above the tabs reads it. */
@HiltViewModel
public class CookingBarViewModel
    @Inject
    constructor(
        private val engine: CookingEngine,
    ) : ViewModel() {
        internal val cooking: StateFlow<CookingSnapshot> get() = engine.snapshot

        internal val now: Long get() = engine.now
    }

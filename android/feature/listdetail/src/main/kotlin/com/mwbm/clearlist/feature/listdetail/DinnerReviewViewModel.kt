package com.mwbm.clearlist.feature.listdetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DinnerPlanWriter
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.DinnerDraft
import com.mwbm.clearlist.core.featureslogic.DinnerPlan
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.ProjectBudget
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** What stops Save, to be worded by the screen; [Words] is the writer's own. */
internal sealed interface DinnerFailure {
    data object BadAmount : DinnerFailure

    data class Rule(
        val problem: DinnerPlan.Problem,
    ) : DinnerFailure

    data class Words(
        val text: String,
    ) : DinnerFailure
}

internal data class DinnerReviewUi(
    val loaded: Boolean = false,
    val draft: DinnerDraft = DinnerDraft(currency = "GBP"),
    /** The money fields as typed, by row id; [BUDGET] is the budget's. */
    val amounts: Map<String, String> = emptyMap(),
    val people: List<AssignablePerson> = emptyList(),
    val recipes: List<Recipe> = emptyList(),
    val saving: Boolean = false,
    val failure: DinnerFailure? = null,
    /** Saved, with something to say before the sheet goes. */
    val saved: DinnerPlanWriter.Saved? = null,
    /** Saved and nothing to say: close now. */
    val done: DinnerPlanWriter.Saved? = null,
) {
    fun amount(id: String): Long? = ProjectEdits.budgetMinor(amounts[id].orEmpty().trim(), draft.currency)

    /** The draft with what is typed in the money fields. */
    val priced: DinnerDraft
        get() = draft.copy(budgetMinor = amount(BUDGET), shopping = draft.shopping.map { it.copy(priceMinor = amount(it.id)) })

    companion object {
        const val BUDGET = "budget"
    }
}

/** "Review Project" for a dinner party (iOS `DinnerReviewSheet`). Nothing is written until [save]. */
@HiltViewModel
public class DinnerReviewViewModel
    @Inject
    constructor(
        private val store: ListStore,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        remembered: RememberedEmoji,
        private val settings: AppSettings,
        clock: Clock,
        repository: ListRepository,
    ) : ViewModel() {
        private val writer = DinnerPlanWriter(store, engine, auth, remembered, clock, price = repository::editItem)
        private val ui = MutableStateFlow(DinnerReviewUi())
        internal val state: StateFlow<DinnerReviewUi> = ui.asStateFlow()

        private var original = DinnerDraft(currency = "GBP")
        private var project: ClearList? = null
        private var started = false

        /** Reads the dinner once, with [suggestion] laid over it. A sheet already open keeps what was typed. */
        internal fun start(
            projectId: UUID?,
            suggestion: DinnerDraft?,
        ) {
            if (started) return
            started = true
            viewModelScope.launch {
                val scope = auth.accountScope
                val found = projectId?.let { id -> store.copies(id).firstOrNull { it.isVisible(scope) } }
                project = found
                original = writer.draft(found, settings[AppSetting.CURRENCY_CODE])
                val draft = suggestion?.let { DinnerPlan.merge(original, it) } ?: original

                fun typed(minor: Long) = ProjectEdits.budgetText(ProjectBudget(minor, draft.currency))
                val amounts = HashMap<String, String>()
                draft.budgetMinor?.let { amounts[DinnerReviewUi.BUDGET] = typed(it) }
                for (line in draft.shopping) line.priceMinor?.let { amounts[line.id] = typed(it) }
                ui.value =
                    DinnerReviewUi(
                        loaded = true,
                        draft = draft,
                        amounts = amounts,
                        people = people(found),
                        recipes = store.recipes(scope).first(),
                    )
            }
        }

        private suspend fun people(list: ClearList?): List<AssignablePerson> {
            val members =
                if (list?.isSharedRemotely == true) {
                    engine.members.value[engine.memberListId(list.id)]
                        .orEmpty()
                        .map { ListMember(it.userId, it.role, it.displayName) }
                } else {
                    emptyList()
                }
            return ListAssignments.people(
                list ?: ClearList(),
                list?.let { store.items(it.key) }.orEmpty(),
                members,
                store.householdMembers().first(),
                auth.currentUserId?.lowercase(),
                engine.myName,
            )
        }

        internal fun change(change: (DinnerDraft) -> DinnerDraft) {
            ui.update { it.copy(draft = change(it.draft)) }
        }

        internal fun amount(
            id: String,
            text: String,
        ) {
            ui.update { it.copy(amounts = it.amounts + (id to text)) }
        }

        /** A recipe as a dish, with its ingredients for the number of guests added to the shopping. */
        internal fun addRecipe(recipe: Recipe) {
            change { draft ->
                val dish = DinnerDraft.Dish(newId(), recipe.name, recipeId = recipe.id.toString())
                val document = recipe.document
                val lines =
                    document?.ingredients.orEmpty().map {
                        DinnerDraft.Buy(newId(), RecipeLineText.line(it, document?.servings, draft.guests).text, saved = false)
                    }
                draft.copy(dishes = draft.dishes + dish, shopping = draft.shopping + lines)
            }
        }

        internal fun newId(): String = "n${UUID.randomUUID()}"

        internal fun save() {
            val now = ui.value
            if (now.saving || !now.loaded || now.saved != null || now.done != null) return
            val rows = now.draft.shopping.mapTo(HashSet()) { it.id } + DinnerReviewUi.BUDGET
            val unread = now.amounts.any { (id, text) -> id in rows && text.isNotBlank() && now.amount(id) == null }
            if (unread) {
                ui.update { it.copy(failure = DinnerFailure.BadAmount) }
                return
            }
            val result = now.priced
            DinnerPlan.problems(result).firstOrNull()?.let { problem ->
                ui.update { it.copy(failure = DinnerFailure.Rule(problem)) }
                return
            }
            ui.update { it.copy(saving = true, failure = null) }
            viewModelScope.launch {
                try {
                    val saved = writer.save(result, original, project, now.people)
                    ui.update {
                        if (saved.notice == null) it.copy(saving = false, done = saved) else it.copy(saving = false, saved = saved)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ui.update { it.copy(saving = false, failure = DinnerFailure.Words(ErrorText.message(e))) }
                }
            }
        }

        /** The sheet has gone: the next opening reads again. */
        internal fun close() {
            started = false
            project = null
            ui.value = DinnerReviewUi()
        }
    }

package com.mwbm.clearlist.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AiDataExport
import com.mwbm.clearlist.core.network.ErrorText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What a card's button does: Android's assistant, or the AI export to the share sheet (iOS: Open Shortcuts App). */
internal enum class ShortcutAction { OPEN_ASSISTANT, SHARE_DATA }

/** One card (iOS `ShortcutConcept`, ViewsAIShortcutsPackView.swift:93-187), its words as resources. */
@Immutable
internal class ShortcutConcept(
    val emoji: String,
    @param:StringRes val name: Int,
    @param:StringRes val description: Int,
    val tags: List<Int>,
    val steps: List<Int>,
    val action: ShortcutAction,
) {
    companion object {
        /** iOS's six, in its order, worded for Android (strings.xml says which words are the owner's to settle). */
        val ALL: List<ShortcutConcept> =
            listOf(
                ShortcutConcept(
                    "🍽️",
                    R.string.ai_meal_name,
                    R.string.ai_meal_description,
                    listOf(R.string.ai_meal_tag),
                    listOf(
                        R.string.ai_meal_step_1,
                        R.string.ai_meal_step_2,
                        R.string.ai_meal_step_3,
                        R.string.ai_meal_step_4,
                        R.string.ai_meal_step_5,
                        R.string.ai_meal_step_6,
                    ),
                    ShortcutAction.OPEN_ASSISTANT,
                ),
                ShortcutConcept(
                    "📊",
                    R.string.ai_spending_name,
                    R.string.ai_spending_description,
                    listOf(R.string.ai_export_tag),
                    listOf(
                        R.string.ai_export_step_1,
                        R.string.ai_export_step_2,
                        R.string.ai_export_step_3,
                        R.string.ai_spending_step_4,
                        R.string.ai_export_step_5,
                    ),
                    ShortcutAction.SHARE_DATA,
                ),
                ShortcutConcept(
                    "🥗",
                    R.string.ai_nutrition_name,
                    R.string.ai_nutrition_description,
                    listOf(R.string.ai_export_tag),
                    listOf(
                        R.string.ai_export_step_1,
                        R.string.ai_export_step_2,
                        R.string.ai_export_step_3,
                        R.string.ai_nutrition_step_4,
                        R.string.ai_export_step_5,
                    ),
                    ShortcutAction.SHARE_DATA,
                ),
                ShortcutConcept(
                    "🧳",
                    R.string.ai_trip_name,
                    R.string.ai_trip_description,
                    listOf(R.string.ai_trip_tag),
                    listOf(R.string.ai_trip_step_1, R.string.ai_trip_step_2, R.string.ai_trip_step_3, R.string.ai_trip_step_4),
                    ShortcutAction.OPEN_ASSISTANT,
                ),
                ShortcutConcept(
                    "🛒",
                    R.string.ai_weekly_name,
                    R.string.ai_weekly_description,
                    listOf(R.string.ai_weekly_tag_read, R.string.ai_weekly_tag_shop),
                    listOf(R.string.ai_weekly_step_1, R.string.ai_weekly_step_2, R.string.ai_weekly_step_3),
                    ShortcutAction.OPEN_ASSISTANT,
                ),
                ShortcutConcept(
                    "💰",
                    R.string.ai_budget_name,
                    R.string.ai_budget_description,
                    listOf(R.string.ai_budget_tag_spending, R.string.ai_budget_tag_data),
                    listOf(R.string.ai_budget_step_1, R.string.ai_budget_step_2),
                    ShortcutAction.OPEN_ASSISTANT,
                ),
            )
    }
}

/** AI Shortcuts Pack's state: the export to hand to the share sheet, or why it couldn't be made. */
@Immutable
public data class AiShortcutsState(
    val sharing: String? = null,
    val error: String? = null,
)

/**
 * AI Shortcuts Pack's view model: Share Data for AI makes the AI export now ([AiDataExport]) for the share sheet, or
 * says why not (AI & Automation's switches, in iOS's words).
 */
@HiltViewModel
public class AiShortcutsViewModel
    @Inject
    constructor(
        private val export: AiDataExport,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(AiShortcutsState())
        public val state: StateFlow<AiShortcutsState> = mutableState.asStateFlow()

        /** Share Data for AI. */
        public fun shareData() {
            viewModelScope.launch {
                val made =
                    try {
                        export.export()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // AI & Automation's refusals in their own words; anything else plainly (the export is made on the phone).
                        mutableState.update { it.copy(error = ErrorText.message(e, ErrorText.TRY_AGAIN)) }
                        return@launch
                    }
                mutableState.update { it.copy(sharing = made) }
            }
        }

        /** The share sheet has the export. */
        public fun shared(): Unit = mutableState.update { it.copy(sharing = null) }

        /** The refusal has been read. */
        public fun errorShown(): Unit = mutableState.update { it.copy(error = null) }
    }

package com.mwbm.clearlist.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.model.ListItem
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A tap on a large widget's row (iOS `ToggleItemIntent`, AppIntentsToggleItemIntent.swift, which the widget's
 * `Button(intent:)` runs): the row's item is ticked, or unticked, as iOS applies its queued toggle
 * ([CompanionToggles], as the shopping notification's rows are, M10c), for the account the widget was drawn for only and
 * never on a view-only copy (a tap there does nothing, as iOS returns quietly). Glance runs it in the app's process,
 * starting it if it isn't running. The widget redraws from the store, as every change does ([WidgetUpdates]; while
 * Glance keeps it composed, at once): iOS's intent edits the widget's snapshot and reloads it in the same way.
 */
public class ToggleItemAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val listId = parameters[LIST_ID] ?: return
        val itemId = parameters[ITEM_ID] ?: return
        val isChecked = parameters[IS_CHECKED] ?: return
        val accountScope = parameters[ACCOUNT_SCOPE] ?: return
        val toggles = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).companionToggles()
        // The sync engine is confined to the main thread.
        withContext(Dispatchers.Main.immediate) { toggle(toggles, listId, itemId, isChecked, accountScope) }
    }

    public companion object {
        public val LIST_ID: ActionParameters.Key<String> = ActionParameters.Key("clearlist.listID")
        public val ITEM_ID: ActionParameters.Key<String> = ActionParameters.Key("clearlist.itemID")

        /** The row's state when it was drawn: the tap asks for the other one (iOS `checked: !isChecked`). */
        public val IS_CHECKED: ActionParameters.Key<Boolean> = ActionParameters.Key("clearlist.isChecked")
        public val ACCOUNT_SCOPE: ActionParameters.Key<String> = ActionParameters.Key("clearlist.accountScope")

        /** Applies a row's tap; the item as it is now, or null when nothing changed. */
        public suspend fun toggle(
            toggles: CompanionToggles,
            listId: String,
            itemId: String,
            isChecked: Boolean,
            accountScope: String,
        ): ListItem? = toggles.toggle(listId, itemId, targetChecked = !isChecked, accountScope = accountScope)
    }
}

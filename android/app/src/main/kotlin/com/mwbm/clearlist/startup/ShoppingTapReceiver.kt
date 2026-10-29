package com.mwbm.clearlist.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.platform.ShoppingTap
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * A tap on a row of the shopping notification (iOS `ToggleItemIntent`, a `LiveActivityIntent` that runs in the app's
 * process): the row's item is ticked, or unticked, as iOS applies its queued toggle ([CompanionToggles]). It works
 * with the app closed too: Android starts the process to deliver it.
 */
@AndroidEntryPoint
class ShoppingTapReceiver : BroadcastReceiver() {
    @Inject lateinit var toggles: CompanionToggles

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val tap = ShoppingTap.from(intent) ?: return
        val pending = goAsync()
        scope.launch {
            try {
                toggles.toggle(tap.listId, tap.itemId, targetChecked = !tap.isChecked, accountScope = tap.accountScope)
            } finally {
                pending.finish()
            }
        }
    }
}

package com.mwbm.clearlist.wear

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mwbm.clearlist.wear.ui.WatchApp
import kotlinx.coroutines.launch

/**
 * The watch app's one screen host (iOS `ClearlistWatchApp`'s window). It starts the session with the phone, and opens
 * the list a Tile's tap names ([EXTRA_LIST_ID]).
 */
class WatchActivity : ComponentActivity() {
    private var requestedList by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = watchGraph
        lifecycleScope.launch {
            graph.started()
            if (savedInstanceState == null) WatchLaunchArguments.apply(intent.extras, graph)
        }
        if (savedInstanceState == null) requestedList = intent.getStringExtra(EXTRA_LIST_ID)
        setContent {
            val state by graph.session.state.collectAsStateWithLifecycle()
            WatchApp(
                state = state,
                onToggle = { list, item -> lifecycleScope.launch { graph.session.toggleItem(list.id, item.id, item.isChecked) } },
                onDismissError = graph.session::dismissSyncError,
                openList = requestedList,
                onListOpened = { requestedList = null },
            )
        }
    }

    /** A Tile's tap while the app runs (singleTop). Public so tests can deliver one as the system does. */
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_LIST_ID)?.let { requestedList = it }
    }

    companion object {
        /** The list to open (the Tile's tap). */
        const val EXTRA_LIST_ID: String = "com.mwbm.clearlist.wear.LIST_ID"
    }
}

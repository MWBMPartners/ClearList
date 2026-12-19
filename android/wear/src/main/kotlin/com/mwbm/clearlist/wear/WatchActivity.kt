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
import com.mwbm.clearlist.wear.standalone.StandaloneUi
import com.mwbm.clearlist.wear.standalone.WatchModeChoice
import com.mwbm.clearlist.wear.ui.WatchApp
import kotlinx.coroutines.flow.MutableStateFlow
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
        val standalone = (application as ClearlistWatchApp).standalone
        setContent {
            val state by graph.session.state.collectAsStateWithLifecycle()
            val signedIn by (standalone?.signedIn ?: MutableStateFlow(true)).collectAsStateWithLifecycle()
            WatchApp(
                state = state,
                onToggle = { list, item -> lifecycleScope.launch { graph.session.toggleItem(list.id, item.id, item.isChecked) } },
                onDismissError = graph.session::dismissSyncError,
                onReview = { list, ids, action -> lifecycleScope.launch { graph.session.review(list.id, ids, action) } },
                onAdd = { list, text -> lifecycleScope.launch { graph.session.addItem(list.id, text) } },
                standalone =
                    standalone?.let { runtime ->
                        StandaloneUi(
                            signedIn = signedIn,
                            onSignIn = { runtime.signIn() },
                            onSignOut = runtime::signOut,
                            redeem = { code -> runtime.client.redeem(code) },
                        )
                    },
                // With the build's switch on and no phone, the way to use the watch alone (W42); off, the empty Home is as it was.
                onUseWithoutPhone =
                    if (BuildConfig.WATCH_STANDALONE && standalone == null) {
                        {
                            WatchModeChoice(this).choseWithoutPhone = true
                            (application as ClearlistWatchApp).graph = (application as ClearlistWatchApp).makeGraph()
                            recreate()
                        }
                    } else {
                        null
                    },
                openList = requestedList,
                onListOpened = { requestedList = null },
            )
        }
    }

    /**
     * Leaving the screen is when the launcher icon follows the phone's style (W41): the received style, if it isn't the one applied.
     * Some launchers restart an app whose icon changes, so never while it's showing.
     */
    override fun onStop() {
        super.onStop()
        val style = watchGraph.session.state.value.style
        if (style != WatchLauncherIcon.appliedStyle()) WatchLauncherIcon.apply(this, style)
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

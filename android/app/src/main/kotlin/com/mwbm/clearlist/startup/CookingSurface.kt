package com.mwbm.clearlist.startup

import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.cooking.CookingEngine
import com.mwbm.clearlist.core.featureslogic.StockEstimate
import com.mwbm.clearlist.core.featureslogic.make
import com.mwbm.clearlist.core.featureslogic.wallTime
import com.mwbm.clearlist.core.platform.CookingNowNotice
import com.mwbm.clearlist.core.wear.CookingGlance
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Cooking away from its own screen (ClearList V2 G9; iOS `CookingSurface`): the ongoing notification, the watch and the
 * record of what was cooked. It follows [CookingEngine], which has no session with V2 off or for another account, so all
 * of it is cleared then. It holds only the step in hand.
 */
class CookingSurface(
    private val notice: CookingNowNotice,
    private val engine: Lazy<CookingEngine>,
    private val homeFeed: Lazy<HomeFeedStore>,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow<CookingGlance?>(null)

    /** What the watch is sent. */
    val glance: StateFlow<CookingGlance?> = current.asStateFlow()

    private var following = false

    fun follow() {
        if (following) return
        following = true
        scope.launch {
            engine.get().snapshot.collect { refresh() }
        }
    }

    /** Draws the step again: after a change, and when a timer's alarm says its time is up. */
    fun refresh() {
        val engine = engine.get()
        val state = engine.state
        val step = CookingGlance.make(state, engine.now)
        current.value = step
        notice.show(step, Instant.ofEpochSecond(engine.wall))
        if (state != null) {
            // Cooking a recipe is what "cook it again" counts from.
            val titles = state.payload.dishes.map { it.title }
            val at = Instant.ofEpochSecond(state.wallTime(state.startedAt))
            scope.launch {
                val store = homeFeed.get()
                val cooked = store.prefs.first().cooked
                if (titles.any { (cooked[StockEstimate.key(it)] ?: Instant.MIN) < at }) store.change { it.recordCooked(titles, at) }
            }
        }
    }
}

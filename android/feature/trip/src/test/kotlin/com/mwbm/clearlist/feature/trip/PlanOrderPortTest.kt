package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.testing.iossources.craftedIds
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Port of iOS `ViewOrderTests.plansInNoStopKeepTheirOrderOnTies` (ViewsRuntimeTests.swift, IOS-E03): the plans that sit in no stop
 * show in sort order, then id, however they arrive. Android sorts them inside the overview composable, so this draws it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class PlanOrderPortTest {
    @get:Rule
    val compose = createComposeRule()

    /** Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash. */
    private val crafted: List<UUID> = craftedIds()

    @Test
    fun plansInNoStopKeepTheirOrderOnTies() {
        val root = ClearList(name = TripSeed.TRIP_NAME, layout = TripLayout.ITINERARY)
        val plans = crafted.mapIndexed { index, id -> ListItem(id = id, name = "Plan ${"%02d".format(index)}", sortOrder = index % 4) }
        val before = plans.sortedWith(compareBy({ it.sortOrder }, { it.id.toString().uppercase() })).map { it.name }
        val harness = TripHarness(TripSeed.Seeded(listOf(root), mapOf(root.id to plans)), withWeather = false)
        compose.setContent {
            TripFrame { Box(Modifier.requiredHeight(6000.dp)) { TripScreen(harness.state, harness.actions, onBack = {}) } }
        }
        for (arrival in listOf(plans, plans.reversed())) {
            harness.items = mapOf(root.id to arrival)
            compose.waitForIdle()
            val drawn =
                compose
                    .onAllNodes(hasText("Plan ", substring = true))
                    .fetchSemanticsNodes()
                    .map { node ->
                        node.layoutInfo.coordinates
                            .positionInRoot()
                            .y to
                            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("")
                    }.filter { it.second?.startsWith("Plan ") == true }
                    .distinctBy { it.second }
                    .sortedBy { it.first }
                    .map { it.second }
            assertEquals(before, drawn)
        }
    }
}

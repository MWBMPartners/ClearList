package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.TripLayout
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** Port of iOS `ViewOrderTests.aTreePlanKeepsItsOrderOnTies` (ViewsRuntimeTests.swift, IOS-E03). */
class TreePlanOrderPortTest {
    /** Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash, then some at random. */
    private val crafted: List<UUID> =
        listOf(
            "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000009",
            "00000000-0000-4000-8000-00000000000b",
            "A0000000-0000-4000-8000-000000000000",
            "90000000-0000-4000-8000-000000000000",
            "b0000000-0000-4000-8000-000000000000",
            "0000000a-0000-4000-8000-000000000000",
            "00000009-0000-4000-8000-000000000000",
            "00000000-a000-4000-8000-000000000000",
            "00000000-9000-4000-8000-000000000000",
            "00000000-0000-4000-F000-000000000000",
            "00000000-0000-4000-8000-F00000000000",
            "00000000-0000-4000-8000-100000000000",
            "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
            "ffffffff-ffff-4fff-bfff-fffffffffffe",
            "00000000-0000-0000-0000-000000000000",
        ).map(UUID::fromString) + List(24) { UUID.randomUUID() }

    /** A pull's plan: lists to upload go parents first, those to remove or detach children first, each by depth and then id. */
    @Test
    fun aTreePlanKeepsItsOrderOnTies() {
        val root = ClearList(name = "Trip", layout = TripLayout.ITINERARY, backupAccountScope = ClearList.UNASSIGNED_SCOPE)
        val stops =
            crafted.take(20).mapIndexed { index, id ->
                ClearList(
                    id = id,
                    name = "Stop $index",
                    layout = TripLayout.ITINERARY,
                    parentListId = root.id,
                    rootListId = root.id,
                    backupAccountScope = ClearList.UNASSIGNED_SCOPE,
                )
            }
        val subs =
            crafted.takeLast(16).mapIndexed { index, id ->
                ClearList(
                    id = id,
                    name = "Sub $index",
                    layout = TripLayout.ITINERARY,
                    parentListId = stops[index % 3].id,
                    rootListId = root.id,
                    backupAccountScope = ClearList.UNASSIGNED_SCOPE,
                )
            }
        val local = listOf(root) + stops + subs

        fun depth(list: ClearList) = if (list.parentListId == root.id) 2 else 3
        val below = local.drop(1)
        val ascending = below.sortedWith(compareBy<ClearList>({ depth(it) }, { it.id.toString().uppercase() })).map { it.id }
        val descending =
            below
                .sortedWith(
                    compareByDescending<ClearList> {
                        depth(it)
                    }.thenByDescending { it.id.toString().uppercase() },
                ).map { it.id }

        val owner = TripTreeSync.plan(root.id, emptyList(), local.shuffled(), { false }, isOwner = true)
        assertEquals(ascending, owner.upload, "Parents first, each level by id")
        val detached = TripTreeSync.plan(root.id, emptyList(), local.shuffled(), { true }, isOwner = true)
        assertEquals(descending, detached.detach, "Children first")
        val member = TripTreeSync.plan(root.id, emptyList(), local.shuffled(), { false }, isOwner = false)
        assertEquals(descending, member.remove, "Children first")
        val readopt = TripTreeSync.readoptCandidates(root.id, local.shuffled(), ClearList.UNASSIGNED_SCOPE)
        assertEquals(ascending, readopt.map { it.id }, "Parents first, each level by id")
    }
}

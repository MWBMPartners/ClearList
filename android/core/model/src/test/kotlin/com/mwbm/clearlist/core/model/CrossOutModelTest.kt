package com.mwbm.clearlist.core.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Ports of iOS `CrossOutModelTests` (ios/ClearlistTests/CrossOutTests.swift:405-655) that are the item's own rules: a
 * tick wins over a cross-out, crossing out again restores, only shared lists sign it (docs/plans/designs/M2-cross-out.md
 * §0, §1). The rest run where their rules live: `CrossOutLogicTest` (core/features-logic), `AppSettingsTest` (the
 * gesture setting) and `AttributionAndRowsTest` (the "Crossed out by" line).
 */
class CrossOutModelTest {
    /** iOS `crossingOutAgainRestoresIt` (CrossOutTests.swift:431-444). */
    @Test
    fun `crossing out again restores it`() {
        val list = ClearList(name = "Groceries", isSharedRemotely = true)
        val crossed = ListItem(name = "Milk").toggledCrossedOut(list, "Sam", NINE_AM)
        assertTrue(crossed.isCrossedOut)
        assertEquals(NINE_AM, crossed.crossedOutAt)
        assertEquals("Sam", crossed.crossedOutBy)
        val restored = crossed.toggledCrossedOut(list, "Sam", NINE_AM.plusSeconds(1))
        assertFalse(restored.isCrossedOut)
        assertTrue(restored.isOpen)
        assertNull(restored.crossedOutAt)
        assertNull(restored.crossedOutBy)
        // Restoring an item that isn't crossed out writes nothing.
        assertSame(restored, restored.withCrossOutCleared())
    }

    /** iOS `aCollectedItemCantBeCrossedOut` (CrossOutTests.swift:446-470). */
    @Test
    fun `a collected item can't be crossed out`() {
        val list = ClearList(name = "Groceries")
        val milk = ListItem(name = "Milk").withChecked(true, null, NINE_AM)
        val stillCollected = milk.withCrossedOut(true, "Sam", NINE_AM)
        assertSame(milk, stillCollected)
        assertNull(stillCollected.crossedOutAt)
        assertNull(stillCollected.crossedOutBy)
        val toggled = milk.toggledCrossedOut(list, "Sam", NINE_AM)
        assertNull(toggled.crossedOutAt)
        assertTrue(toggled.isChecked)

        // Ticking a crossed-out item collects it and clears the cross-out.
        val bread = ListItem(name = "Bread").withCrossedOut(true, "Sam", NINE_AM).withChecked(true, "Olive", NINE_AM.plusSeconds(60))
        assertTrue(bread.isChecked)
        assertEquals("Olive", bread.checkedBy)
        assertNull(bread.crossedOutAt)
        assertNull(bread.crossedOutBy)
        assertFalse(bread.isCrossedOut)

        // An older build ticked a crossed-out item and left the time: a tick wins, and unticking clears what was left (it
        // never comes back crossed out).
        val eggs = ListItem(name = "Eggs", isChecked = true, crossedOutAt = NINE_AM)
        assertFalse(eggs.isCrossedOut)
        assertFalse(eggs.isOpen)
        val unticked = eggs.withChecked(false, null, NINE_AM)
        assertFalse(unticked.isChecked)
        assertNull(unticked.crossedOutAt)
        assertTrue(unticked.isOpen)
    }

    /** iOS `sharedListsNameWhoCrossedItOutAndPersonalListsDont` (CrossOutTests.swift:472-486): the item's part. */
    @Test
    fun `shared lists name who crossed it out and personal lists don't`() {
        val shared = ClearList(name = "Party", isSharedRemotely = true)
        val cake = ListItem(name = "Cake").toggledCrossedOut(shared, "Sam", NINE_AM)
        assertEquals("Sam", cake.crossedOutBy)
        assertEquals(NINE_AM, cake.crossedOutAt)

        val personal = ClearList(name = "Groceries")
        val milk = ListItem(name = "Milk").toggledCrossedOut(personal, "Sam", NINE_AM)
        assertTrue(milk.isCrossedOut)
        assertNull(milk.crossedOutBy)
    }

    /** iOS `crossOutGestureDefaultsToDoubleTap` (CrossOutTests.swift:591-600): the choice's raw values. */
    @Test
    fun `the cross out gesture reads unknown values as double tap`() {
        assertEquals(CrossOutGesture.DOUBLE_TAP, CrossOutGesture.fromRaw(""))
        assertEquals(CrossOutGesture.DOUBLE_TAP, CrossOutGesture.fromRaw("bogus"))
        assertEquals(CrossOutGesture.DOUBLE_TAP, CrossOutGesture.fromRaw("DoubleTap"))
        assertEquals(CrossOutGesture.DOUBLE_TAP, CrossOutGesture.fromRaw(null))
        assertEquals(CrossOutGesture.DOUBLE_TAP, CrossOutGesture.fromRaw("doubleTap"))
        assertEquals(CrossOutGesture.LONG_PRESS, CrossOutGesture.fromRaw("longPress"))
        assertEquals(listOf("doubleTap", "longPress"), CrossOutGesture.entries.map { it.raw })
    }

    private companion object {
        /** 2026-11-07T09:00:00Z. */
        val NINE_AM: Instant = Instant.ofEpochSecond(1_794_042_000)
    }
}

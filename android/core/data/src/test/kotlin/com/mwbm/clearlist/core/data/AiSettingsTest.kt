package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports of iOS Cycle1CompanionTests' AI permission defaults and Cycle2IntentTests' `requireOnlyThrowsWhenNotAllowed`. */
class AiSettingsTest {
    @Test
    fun `sub-permissions default on but the master switch gates them`() {
        val store = InMemoryPreferenceStore()
        val settings = AiSettings(store)
        val keys = AiSettings.PERMISSION_KEYS
        assertTrue(keys.none { settings.allows(it) })

        // Settings shows every sub-toggle on but never writes it until touched.
        settings.set(AiSettings.MASTER_KEY, true)
        assertTrue(keys.all { settings.allows(it) })

        settings.set(AiSettings.CHECKING_OFF_KEY, false)
        assertFalse(settings.allows(AiSettings.CHECKING_OFF_KEY))
        assertTrue(settings.allows(AiSettings.ADDING_ITEMS_KEY))

        settings.set(AiSettings.MASTER_KEY, false)
        assertFalse(settings.allows(AiSettings.ADDING_ITEMS_KEY))
        assertFalse(AiSettings(null).allows(AiSettings.ADDING_ITEMS_KEY))
        AiSettings(null).set(AiSettings.MASTER_KEY, true)
    }

    @Test
    fun `each action reads its own switch`() {
        val store = InMemoryPreferenceStore()
        val settings = AiSettings(store)
        settings.set(AiSettings.MASTER_KEY, true)
        val switches =
            mapOf(
                AiSettings.ADDING_ITEMS_KEY to { settings.canAddItems },
                AiSettings.READING_LISTS_KEY to { settings.canReadLists },
                AiSettings.READING_SPENDING_KEY to { settings.canReadSpending },
                AiSettings.CREATING_LISTS_KEY to { settings.canCreateLists },
                AiSettings.CHECKING_OFF_KEY to { settings.canCheckOff },
            )
        for ((key, read) in switches) {
            assertTrue(read(), key)
            settings.set(key, false)
            assertFalse(read(), key)
            assertEquals(4, switches.values.count { it() }, key)
            settings.set(key, true)
        }
        // The same keys as iOS.
        assertEquals(
            listOf(
                "clearlist.ai.addingItems",
                "clearlist.ai.readingLists",
                "clearlist.ai.readingSpending",
                "clearlist.ai.creatingLists",
                "clearlist.ai.checkingOff",
            ),
            AiSettings.PERMISSION_KEYS,
        )
        assertEquals("clearlist.ai.enabled", AiSettings.MASTER_KEY)
    }

    @Test
    fun `require only throws when not allowed, saying why`() {
        val settings = AiSettings(InMemoryPreferenceStore())
        settings.require(true, "Adding items")
        val off = assertFailsWith<AiPermissionException.AiDisabled> { settings.require(false, "Adding items") }
        assertEquals("AI & Automation is turned off. Enable it in Clearlist Settings → AI & Automation.", off.message)
        settings.set(AiSettings.MASTER_KEY, true)
        val feature = assertFailsWith<AiPermissionException.FeatureDisabled> { settings.require(false, "Adding items") }
        assertEquals("Adding items is turned off. Enable it in Clearlist Settings → AI & Automation.", feature.message)
        assertEquals("Adding items", feature.action)
    }
}

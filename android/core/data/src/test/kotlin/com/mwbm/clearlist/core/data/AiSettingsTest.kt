package com.mwbm.clearlist.core.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports of iOS Cycle1CompanionTests' AI permission defaults and Cycle2IntentTests' `requireOnlyThrowsWhenNotAllowed`. */
class AiSettingsTest {
    @Test
    fun `sub-permissions default on but the master switch gates them`() =
        runTest {
            val settings = AiSettings(InMemoryAppSettings())
            val switches = AiSettings.PERMISSIONS
            assertTrue(switches.none { settings.allows(it) })

            // Settings shows every sub-toggle on but never writes it until touched.
            settings.set(AiSettings.MASTER, true)
            assertTrue(switches.all { settings.allows(it) })

            settings.set(AppSetting.AI_CHECKING_OFF, false)
            assertFalse(settings.allows(AppSetting.AI_CHECKING_OFF))
            assertTrue(settings.allows(AppSetting.AI_ADDING_ITEMS))

            settings.set(AiSettings.MASTER, false)
            assertFalse(settings.allows(AppSetting.AI_ADDING_ITEMS))
            assertFalse(AiSettings(null).allows(AppSetting.AI_ADDING_ITEMS))
            AiSettings(null).set(AiSettings.MASTER, true)
        }

    @Test
    fun `each action reads its own switch`() =
        runTest {
            val settings = AiSettings(InMemoryAppSettings())
            settings.set(AiSettings.MASTER, true)
            val switches =
                mapOf(
                    AppSetting.AI_ADDING_ITEMS to { settings.canAddItems },
                    AppSetting.AI_READING_LISTS to { settings.canReadLists },
                    AppSetting.AI_READING_SPENDING to { settings.canReadSpending },
                    AppSetting.AI_CREATING_LISTS to { settings.canCreateLists },
                    AppSetting.AI_CHECKING_OFF to { settings.canCheckOff },
                )
            for ((switch, read) in switches) {
                assertTrue(read(), switch.key)
                settings.set(switch, false)
                assertFalse(read(), switch.key)
                assertEquals(4, switches.values.count { it() }, switch.key)
                settings.set(switch, true)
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
    fun `require only throws when not allowed, saying why`() =
        runTest {
            val settings = AiSettings(InMemoryAppSettings())
            settings.require(true, "Adding items")
            val off = assertFailsWith<AiPermissionException.AiDisabled> { settings.require(false, "Adding items") }
            assertEquals("AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation.", off.message)
            settings.set(AiSettings.MASTER, true)
            val feature = assertFailsWith<AiPermissionException.FeatureDisabled> { settings.require(false, "Adding items") }
            assertEquals("Adding items is turned off. Enable it in ClearList Settings → AI & Automation.", feature.message)
            assertEquals("Adding items", feature.action)
        }

    @Test
    fun `a switch that isn't a boolean reads as its default`() =
        runTest {
            // iOS: `defaults.object(forKey:) as? Bool ?? true` (UtilitiesAISettings.swift:53).
            val stored = InMemoryAppSettings()
            stored.set(AiSettings.MASTER, true)
            stored.putRaw(AiSettings.READING_LISTS_KEY, "false")
            assertTrue(AiSettings(stored).canReadLists)
            // A master switch that isn't a boolean is unreadable, so AI stays off, its default.
            stored.putRaw(AiSettings.MASTER_KEY, "true")
            assertFalse(AiSettings(stored).isEnabled)
        }

    @Test
    fun `the effective permission follows both switches as they change`() =
        runTest {
            val stored = InMemoryAppSettings()
            val settings = AiSettings(stored)
            val adding = settings.allowsFlow(AppSetting.AI_ADDING_ITEMS)
            assertFalse(adding.first())
            stored.set(AiSettings.MASTER, true)
            assertTrue(adding.first())
            stored.set(AppSetting.AI_ADDING_ITEMS, false)
            assertFalse(adding.first())
            assertFalse(AiSettings(null).allowsFlow(AppSetting.AI_ADDING_ITEMS).first())
        }
}

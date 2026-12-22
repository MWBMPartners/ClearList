package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.testing.iossources.IosSources
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads iOS's App Intents (`ios/Clearlist/AppIntents*.swift`, in this repository) and checks [AppIntent] against
 * them: every intent Siri and the Shortcuts app can run is here, with iOS's title, the switches its
 * `AISettings.require` checks and the action it names, its parameters (required or optional as Swift declares them)
 * and `openAppWhenRun`; and every App Shortcut's `shortTitle` and `systemImageName`. An intent iOS adds or changes
 * fails this test until Android's follows.
 */
class IosIntentSourcesTest {
    private val sources: Map<String, String> by lazy {
        val directory =
            IosSources.inputDir()
        val files = directory.listFiles { file -> file.name.startsWith("AppIntents") && file.extension == "swift" }.orEmpty()
        assertTrue(files.size > 10, "the iOS app's App Intents are at $directory")
        files.associate { it.name to it.readText() }
    }

    private class IosIntent(
        val id: String,
        val title: String,
        val permissions: Set<AppSetting<Boolean>>,
        val action: String?,
        val required: List<String>,
        val optional: List<String>,
    )

    /** iOS's `AISettings.canX` properties and the switch each reads (UtilitiesAISettings.swift). */
    private val switches =
        mapOf(
            "canAddItems" to AppSetting.AI_ADDING_ITEMS,
            "canReadLists" to AppSetting.AI_READING_LISTS,
            "canReadSpending" to AppSetting.AI_READING_SPENDING,
            "canCreateLists" to AppSetting.AI_CREATING_LISTS,
            "canCheckOff" to AppSetting.AI_CHECKING_OFF,
        )

    private val intentType = Regex("""struct (\w+)Intent: AppIntent""")
    private val title = Regex("""static let title: LocalizedStringResource = "([^"]+)"""")
    private val require = Regex("""AISettings\.require\((.+?), for: "([^"]+)"\)""")
    private val parameter = Regex("""@Parameter\([^\n]*\)\s+var (\w+): (\w+)(\?)?""")

    /**
     * iOS intents with no Android counterpart yet: Save to ClearList (S2-06, `AppIntentsSaveToClearListIntent.swift`) captures into the
     * Smart Inbox from Shortcuts and Siri; Android's launcher shortcuts and Assistant port it with the inbox's capture (A-05).
     * Start Cooking and Next Cooking Step (ClearList V2, behind its switch) are offered to Siri and Shortcuts only; Android has
     * no launcher shortcut or App Action for cooking yet (OWNER REVIEW).
     * Cooking Timer is Android's notification buttons; Show Today and Open a List are launcher shortcuts to
     * `clearlist://today` and `clearlist://list?id=`, not intents that answer (`LauncherShortcuts`).
     * Ask ClearList opens the Ask field and sends nothing: Android's is a launcher shortcut to `clearlist://ask`.
     */
    private val notOnAndroidYet =
        setOf("SaveToClearList", "StartCooking", "CookingNextStep", "CookingTimer", "ShowToday", "OpenNamedList", "AskClearList")

    /** Every discoverable intent (`ToggleItemIntent`, the widget's and Live Activity's, isn't). */
    private val iosIntents: List<IosIntent> by lazy {
        sources.values.mapNotNull { text ->
            val id =
                intentType
                    .find(text)
                    ?.groupValues
                    ?.get(1)
                    ?.takeIf { it !in notOnAndroidYet } ?: return@mapNotNull null
            if ("static let isDiscoverable = false" in text) return@mapNotNull null
            val rule = require.find(text)
            val parameters = parameter.findAll(text).map { it.groupValues[1] to it.groupValues[3].isNotEmpty() }.toList()
            IosIntent(
                id = id,
                title = title.find(text)?.groupValues?.get(1) ?: fail("$id has no title"),
                permissions =
                    rule
                        ?.groupValues
                        ?.get(1)
                        ?.split("&&")
                        ?.map { switches[it.trim().removePrefix("AISettings.")] ?: fail("$id checks ${it.trim()}") }
                        ?.toSet()
                        .orEmpty(),
                action = rule?.groupValues?.get(2),
                required = parameters.filter { !it.second }.map { it.first },
                optional = parameters.filter { it.second }.map { it.first },
            )
        }
    }

    @Test
    fun `every intent iOS offers is one, with iOS's title, rule and parameters`() {
        assertEquals(16, iosIntents.size)
        assertEquals(iosIntents.map { it.id }.toSet(), AppIntent.entries.map { it.id }.toSet())
        for (ios in iosIntents) {
            val intent = AppIntent.of(ios.id) ?: fail("no ${ios.id}")
            assertEquals(ios.title, intent.title, ios.id)
            assertEquals(ios.permissions, intent.permissions.toSet(), ios.id)
            assertEquals(ios.action, intent.action, ios.id)
            assertEquals(ios.required, intent.required, ios.id)
            assertEquals(ios.optional, intent.optional, ios.id)
        }
    }

    @Test
    fun `every App Shortcut keeps iOS's short title and symbol`() {
        val provider = sources.getValue("AppIntentsShortcutsProvider.swift")
        val shortcut =
            Regex(
                """AppShortcut\(\s*intent: (\w+)Intent\(\),.*?shortTitle: "([^"]+)",\s*systemImageName: "([^"]+)"""",
                RegexOption.DOT_MATCHES_ALL,
            )
        val shortcuts =
            shortcut
                .findAll(provider)
                .filter { it.groupValues[1] !in notOnAndroidYet }
                .associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
        assertEquals(9, shortcuts.size)
        for (intent in AppIntent.entries) {
            val (shortTitle, symbol) = shortcuts[intent.id] ?: (null to null)
            assertEquals(shortTitle, intent.shortTitle, intent.id)
            assertEquals(symbol, intent.systemImage, intent.id)
        }
    }

    @Test
    fun `iOS's refusals are AiPermissionException's words`() {
        val settings = File(IosSources.inputDir(), "UtilitiesAISettings.swift").readText()
        assertTrue("\"AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation.\"" in settings)
        assertTrue("\"\\(action) is turned off. Enable it in ClearList Settings → AI & Automation.\"" in settings)
        assertEquals(
            "AI & Automation is turned off. Enable it in ClearList Settings → AI & Automation.",
            AiPermissionException.AiDisabled().message,
        )
        assertEquals(
            "Reading lists is turned off. Enable it in ClearList Settings → AI & Automation.",
            AiPermissionException.FeatureDisabled("Reading lists").message,
        )
    }
}

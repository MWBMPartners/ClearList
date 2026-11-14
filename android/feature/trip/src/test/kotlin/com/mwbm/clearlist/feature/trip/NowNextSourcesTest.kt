package com.mwbm.clearlist.feature.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Now and next's words and identifiers against the Swift they come from (holiday plan M9a §2.9): the "Know when to leave" card
 * (ViewsLeavePromptCard.swift), the keys and the day link (ServicesNowNext.swift) and the Settings toggle (ViewsSettingsView.swift).
 * A change on iOS fails here until Android follows.
 */
class NowNextSourcesTest {
    private val strings: Map<String, String> by lazy {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/values/strings.xml"))
                .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private val ios: File by lazy {
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .map { File(it, "ios/Clearlist") }
            .first { it.isDirectory }
    }

    private fun swift(file: String): String = File(ios, file).readText()

    private val card = "ViewsLeavePromptCard.swift"

    private val cardBody: String by lazy {
        val text = swift(card)
        text.substring(text.indexOf("struct LeavePromptCard: View"))
    }

    private val kotlin: String by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    @Test
    fun `the card's words are iOS's`() {
        for (
        (name, text) in
        listOf(
            "leave_prompt_title" to "Know when to leave",
            "leave_prompt_message" to "Get a reminder 10 minutes before you need to set off for your next plan.",
            "leave_prompt_on" to "Turn On",
            "leave_prompt_not_now" to "Not Now",
        )
        ) {
            assertTrue("$name: `$text` isn't in $card", "Text(\"$text\")" in cardBody)
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the card's identifiers and symbol are iOS's, each a testTag here`() {
        for (id in listOf("leave-prompt", "leave-prompt-on", "leave-prompt-dismiss")) {
            assertTrue("$id isn't in $card", ".accessibilityIdentifier(\"$id\")" in cardBody)
            assertTrue("$id isn't a testTag", "\"$id\"" in kotlin)
        }
        assertTrue("Image(systemName: \"bell.badge\")" in cardBody)
        assertTrue("SymbolIcon(\"bell.badge\"" in kotlin)
        // 44 pt on iOS, 48 dp here.
        assertTrue("frame(minWidth: 44, minHeight: 44)" in cardBody)
        assertTrue("heightIn(min = 48.dp)" in kotlin)
    }

    @Test
    fun `the card is the first row of today's current page, above Now and next, and asks through the same rule`() {
        val day = swift("ViewsTripDayView.swift")
        val rule = "LeavePrompt.shows(enabled: leaveReminders, notAskedYet: LeavePromptCard.notAskedYet(leaveAuth),"
        assertTrue(rule in day)
        assertTrue("isCurrent, LeavePrompt.shows" in day)
        assertTrue(
            "isToday: true" in day && "hasUpcomingTimedPlan: LeavePromptCard.hasUpcomingTimedPlan(plans, now: LeavePromptCard.now)" in day,
        )
        assertTrue(day.indexOf("LeavePromptCard(status: \$leaveAuth)") < day.indexOf("NowNextBanner(plans:"))
        val screen = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripDayScreen.kt").readText()
        assertTrue(screen.indexOf("leave-prompt") in 0 until screen.indexOf("\"now-next\""))
        assertTrue("if (active)" in screen)
        assertTrue("LeavePrompt.shows(enabled, notAsked, dismissed, isToday = true" in kotlin)
    }

    @Test
    fun `the card's rule for a plan to come is iOS's`() {
        assertTrue("return start > now && !item.isChecked && !item.isCrossedOut" in cardBody)
        assertTrue("start > now && !item.isChecked && !item.isCrossedOut" in kotlin)
    }

    @Test
    fun `the keys and the day link are iOS's`() {
        val service = swift("ServicesNowNext.swift")
        assertTrue("static let dismissedKey = \"clearlist.trip.leavePromptDismissed\"" in service)
        assertTrue("static let openTripDayKey = \"clearlist.openTripDay\"" in service)
        assertTrue("defaults.set(stored(target), forKey: LeaveReminders.openTripDayKey)" in service)
        // The opener's three outcomes: open once, clear an invalid key, leave another trip's.
        val root = swift("ViewsTripRootView.swift")
        assertTrue("case .open(let request):" in root)
        assertTrue(
            "guard let target = TripDayLink.parseStored(stored), let stop = UUID(uuidString: target.stopID) else { return .clear }" in root,
        )
        assertTrue("return stops.contains(stop) ? .open(TripDayRequest(stop: stop, day: target.day)) : .keep" in root)
        val state = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripState.kt").readText()
        assertTrue("return if (stop in stops) Resolution.Open(stop, target.day) else Resolution.Keep" in state)
        assertTrue("Resolution.Clear" in state)
    }

    @Test
    fun `the Settings toggle and its footnote are iOS's`() {
        val settings = swift("ViewsSettingsView.swift")
        assertTrue("Toggle(\"Leave Reminders\", isOn: \$leaveReminders)" in settings)
        assertTrue(".accessibilityIdentifier(\"settings-leave-reminders\")" in settings)
        assertTrue("Text(\"Turn on notifications for Clearlist in Settings to get them.\")" in settings)
        assertTrue(".accessibilityIdentifier(\"settings-leave-reminders-off\")" in settings)
        assertTrue("if leaveReminders && notificationsRefused {" in settings)
        assertTrue(
            "\\n\\nDuring a trip, Leave Reminders tell you 10 minutes before you need to set off for your next plan." in settings,
        )
        val settingsKotlin =
            File("../settings/src/main/kotlin/com/mwbm/clearlist/feature/settings/SettingsSections.kt").readText()
        for (tag in listOf("settings-leave-reminders", "settings-leave-reminders-off")) assertTrue("\"$tag\"" in settingsKotlin)
        assertTrue("state.isOn(AppSetting.LEAVE_REMINDERS) && leaveRemindersRefused" in settingsKotlin)
        val settingsStrings = File("../settings/src/main/res/values/strings.xml").readText()
        assertTrue("<string name=\"settings_leave_reminders\">Leave Reminders</string>" in settingsStrings)
        assertTrue(
            "<string name=\"settings_leave_reminders_off\">Turn on notifications for Clearlist in Settings to get them.</string>" in
                settingsStrings,
        )
    }

    @Test
    fun `the seed's today flag and open-day argument are iOS's`() {
        val seed = swift("ServicesTripSeed.swift")
        assertTrue("clearlist.uiTestSeedTripToday" in seed && "? 0 : 3" in seed)
        assertTrue("static let openDayKey = \"clearlist.uiTestOpenTripDay\"" in seed)
        assertEquals("clearlist.uiTestOpenTripDay", TripSeed.OPEN_DAY_ARG)
        assertEquals(listOf(0L, 3L), listOf(TripSeed.TODAY_OFFSET, TripSeed.FIRST_DAY_OFFSET))
        for (plan in listOf("Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral")) {
            assertTrue("$plan isn't in the iOS seed", "plan(\"$plan\"" in seed)
            assertTrue(
                "$plan isn't in the Android seed",
                TripSeed.build("2026-11-12", travel = true).items.values.flatten().any {
                    it.name ==
                        plan
                },
            )
        }
    }
}

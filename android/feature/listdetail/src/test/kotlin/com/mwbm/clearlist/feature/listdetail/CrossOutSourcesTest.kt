package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.core.designsystem.component.CrossOutFade
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Crossing out against the Swift it comes from (holiday plan M2: ViewsListDetailView.swift, ViewsComponentsItemRow.swift,
 * ViewsArchivedListDetailView.swift, ViewsSettingsView.swift, UtilitiesCrossOut.swift), so a change on iOS fails here
 * until Android follows: each string, accessibility identifier and symbol, and the fade, window and row order.
 */
class CrossOutSourcesTest {
    private val module = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
    private val android = generateSequence(module) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    private fun strings(path: String) = AndroidStrings.read(File(android, path).path) { it.replace("\\'", "'").replace("\\n", "\n") }

    private val strings =
        strings("feature/listdetail/src/main/res/values/strings.xml") +
            strings("feature/settings/src/main/res/values/strings.xml") +
            strings("feature/home/src/main/res/values/strings.xml") +
            strings("core/designsystem/src/main/res/values/strings.xml")

    private fun swift(file: String): String = IosSources.swift(file)

    private fun kotlin(path: String): String = File(android, path).readText()

    private val list = "ViewsListDetailView.swift"
    private val row = "ViewsComponentsItemRow.swift"
    private val archive = "ViewsArchivedListDetailView.swift"
    private val settings = "ViewsSettingsView.swift"
    private val cross = "UtilitiesCrossOut.swift"

    @Test
    fun `the cross out strings are iOS's words`() {
        val table =
            listOf(
                listOf("menu_cross_out", list, "Label(item.isCrossedOut ? \"Restore\" : \"Cross Out\"", "Cross Out"),
                listOf("menu_restore_crossed_out", list, "Label(item.isCrossedOut ? \"Restore\" : \"Cross Out\"", "Restore"),
                listOf(
                    "menu_cross_out",
                    list,
                    "crossOutLabel: canCrossOut(item) ? (item.isCrossedOut ? \"Restore\" : \"Cross Out\") : nil",
                    "Cross Out",
                ),
                listOf("item_crossed_out", list, ".accessibilityValue(item.isCrossedOut ? \"Crossed out\" : \"\")", "Crossed out"),
                listOf("archive_crossed_out", archive, "item.isCrossedOut ? \"Crossed out\" : \"Not collected\"", "Crossed out"),
                listOf("archive_collected", archive, ".accessibilityValue(item.isChecked ? \"Collected\"", "Collected"),
                listOf(
                    "item_crossed_out_by",
                    "ServicesSharedListItemMerge.swift",
                    "return \"Crossed out by \\(name)\"",
                    "Crossed out by %1\$s",
                ),
                listOf(
                    "settings_cross_out_with",
                    settings,
                    "Picker(\"Cross Out With\", selection: \$crossOutGestureRaw)",
                    "Cross Out With",
                ),
                listOf("settings_cross_out_double_tap", cross, "self == .doubleTap ? \"Double Tap\" : \"Long-Press Menu\"", "Double Tap"),
                listOf(
                    "settings_cross_out_long_press",
                    cross,
                    "self == .doubleTap ? \"Double Tap\" : \"Long-Press Menu\"",
                    "Long-Press Menu",
                ),
                listOf(
                    "settings_lists_footer",
                    settings,
                    "Text(\"Crossing out keeps an item on the list, struck through, without collecting it. " +
                        "With Double Tap, opening an item waits a moment for a second tap.\")",
                    "Crossing out keeps an item on the list, struck through, without collecting it. " +
                        "With Double Tap, opening an item waits a moment for a second tap.",
                ),
                // The trip settings' footer, under Travel since the Settings clean-up (ViewsSettingsView.swift:779).
                listOf(
                    "settings_trip_footer",
                    settings,
                    "Text(\"When a plan moves or runs longer, later plans that day move with it if they'd overlap." +
                        "\\n\\nThe travel time between two plans with places is for the default travel mode unless you change it " +
                        "for that gap." +
                        "\\n\\nDuring a trip, Leave Reminders tell you 10 minutes before you need to set off for your next plan.\")",
                    "When a plan moves or runs longer, later plans that day move with it if they'd overlap." +
                        "\n\nThe travel time between two plans with places is for the default travel mode unless you change it " +
                        "for that gap." +
                        "\n\nDuring a trip, Leave Reminders tell you 10 minutes before you need to set off for your next plan.",
                ),
                listOf("settings_shift_later", settings, "Toggle(\"Shift Later Plans\", isOn: \$shiftLaterPlans)", "Shift Later Plans"),
            )
        for ((name, file, source, text) in table) {
            assertTrue("$name: `$source` isn't in $file", source in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the cross out identifier, symbols and values are iOS's`() {
        assertTrue("accessibilityIdentifier(\"cross-out-gesture\")" in swift(settings))
        // Holiday plan M5: the Shift Later Plans toggle (ViewsSettingsView.swift:774-775).
        assertTrue("accessibilityIdentifier(\"settings-shift-later\")" in swift(settings))
        val sections = kotlin("feature/settings/src/main/kotlin/com/mwbm/clearlist/feature/settings/SettingsSections.kt")
        assertTrue("testTag(\"settings-shift-later\")" in sections && "AppSetting.SHIFT_LATER_PLANS" in sections)
        // The picker row tags itself with the identifier it is given (the Temperature row shares it, M4).
        val controls = kotlin("feature/settings/src/main/kotlin/com/mwbm/clearlist/feature/settings/Controls.kt")
        assertTrue("MenuPickerRow(position, title, \"cross-out-gesture\"" in controls && "testTag = tag" in controls)
        // The menu's symbols, in the menu's order: details, collected, cross out, link, who's getting it, delete.
        val menu = swift(list).substringAfter(".contextMenu {").substringBefore("// MARK: Toolbar")
        val order =
            listOf(
                "View Details",
                "Label(item.isChecked ? \"Uncollect\" : \"Collect\"",
                "systemImage: item.isCrossedOut ? \"arrow.uturn.backward\" : \"strikethrough\"",
                "Open Link",
                "Who's Getting It",
                "Delete",
            )
        val at = order.map { menu.indexOf(it).also { index -> assertTrue("`$it` isn't in the context menu", index >= 0) } }
        assertEquals(at.sorted(), at)
        val drawables = kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/icon/SfSymbolDrawables.kt")
        for (symbol in listOf("strikethrough", "arrow.uturn.backward")) assertTrue("$symbol has no drawable", "\"$symbol\" to" in drawables)
        val items = kotlin("feature/listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailItems.kt")
        assertTrue("\"strikethrough\"" in items && "\"arrow.uturn.backward\"" in items)
    }

    @Test
    fun `the fade, the window and the second line are iOS's`() {
        val fade = swift(cross)
        assertTrue("static let crossedOut = 0.45" in fade)
        assertTrue("static let crossedOutHighContrast = 0.7" in fade)
        assertTrue("static let window: TimeInterval = 0.3" in fade)
        assertEquals(0.45f, CrossOutFade.CROSSED_OUT, 0f)
        assertEquals(0.7f, CrossOutFade.CROSSED_OUT_HIGH_CONTRAST, 0f)
        assertEquals(1f, CrossOutFade.alpha(false, true), 0f)
        assertEquals(0.45f, CrossOutFade.alpha(true, false), 0f)
        assertEquals(0.7f, CrossOutFade.alpha(true, true), 0f)

        val itemRow = swift(row)
        assertTrue("ItemAttribution.crossedOutText(by: item.isCrossedOut ? item.crossedOutBy : nil)" in itemRow)
        val line = itemRow.substringAfter("if let text = crossedOutText {").substringBefore("} else if")
        assertTrue(".appFont(size: 12)" in line && ".foregroundStyle(theme.textSecondary)" in line)
        assertTrue("color: item.isCrossedOut ? theme.text : theme.textSecondary" in itemRow)
        assertTrue("assignee?.isMe == true && !item.isChecked && !item.isCrossedOut" in itemRow)
        assertTrue(".animation(.easeInOut(duration: 0.2), value: item.isCrossedOut)" in itemRow)
        // The fade covers the emoji, name, photo badge, compact meta, link chip and quantity chip, and the second line
        // unless it is "Crossed out by …", which stays readable.
        assertTrue(itemRow.split(".opacity(fade)").size - 1 >= 5)
        assertTrue(".opacity(crossedOutText == nil ? fade : 1)" in itemRow)
        val androidRow = kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/ItemRow.kt")
        assertTrue("Modifier.alpha(if (it is ItemSecondLine.CrossedOutBy) 1f else fade)" in androidRow)

        val screen = swift(list)
        assertTrue("item.link.flatMap(LinkURL.openURL)" in screen)
        assertTrue("usesDoubleTap" in screen && "!isReadOnlyShare" in screen)
        val windowMillis = kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/CrossOutFade.kt")
        assertTrue("0.45f" in windowMillis && "0.7f" in windowMillis)
    }
}

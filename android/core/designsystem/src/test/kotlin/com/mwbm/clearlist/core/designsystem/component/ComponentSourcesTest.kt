package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.designsystem.iosSource
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The components' words and timings against the Swift views they come from, so a change on iOS fails here until
 * Android follows. Strings are read from res/values/strings.xml and found, as Swift writes them, in the source.
 */
class ComponentSourcesTest {
    // Android's resource escapes: surrounding quotes keep spaces, \' is an apostrophe.
    private val strings: Map<String, String> by lazy { AndroidStrings.read { it.removeSurrounding("\"").replace("\\'", "'") } }

    private fun swift(file: String) = iosSource("Clearlist/$file").readText()

    /**
     * Each string: its name, the Swift file, the Swift text there, and the Android text (Swift's interpolation as
     * `%1$s`; for the checkbox hints, what follows TalkBack's own "Double-tap to").
     */
    private val table =
        listOf(
            listOf("checkbox_collected", "ViewsComponentsItemRow.swift", "\"Collected\"", "Collected"),
            listOf("checkbox_not_collected", "ViewsComponentsItemRow.swift", "\"Not collected\"", "Not collected"),
            listOf("checkbox_action_collect", "ViewsComponentsItemRow.swift", "\"Double-tap to collect\"", "collect"),
            listOf("checkbox_action_uncollect", "ViewsComponentsItemRow.swift", "\"Double-tap to uncollect\"", "uncollect"),
            listOf("item_has_photo", "ViewsComponentsItemRow.swift", "\"Has a photo\"", "Has a photo"),
            listOf("item_yours", "ViewsComponentsItemRow.swift", "\"Yours\"", "Yours"),
            listOf("item_collected_by", "ViewsComponentsItemRow.swift", "\"Collected by \\(checkedBy)\"", "Collected by %1\$s"),
            listOf("chips_suggested", "ViewsComponentsQuickAddChips.swift", "Text(\"Suggested: \")", "Suggested: "),
            listOf("chips_more_ellipsis", "ViewsComponentsQuickAddChips.swift", "Text(\"More…\")", "More…"),
            listOf("chips_more", "ViewsComponentsQuickAddChips.swift", "Text(\"More\")", "More"),
            listOf("tab_lists", "ViewsComponentsStyleKit.swift", "(\"Lists\", \"list.bullet\")", "Lists"),
            listOf("tab_analytics", "ViewsComponentsStyleKit.swift", "(\"Analytics\", \"chart.bar\")", "Analytics"),
            listOf("new_list", "ViewsComponentsStyleKit.swift", "Label(\"New List\", systemImage: \"plus\")", "New List"),
            listOf("add_bar_placeholder", "ViewsListDetailView.swift", "\"Add an item…\"", "Add an item…"),
            listOf("add_bar_placeholder_tint", "ViewsListDetailView.swift", "\"Add something…\"", "Add something…"),
            listOf("add_bar_camera", "ViewsListDetailView.swift", "\"camera\", label: \"Scan text with camera\"", "Scan text with camera"),
            listOf("add_bar_barcode", "ViewsListDetailView.swift", "\"barcode.viewfinder\", label: \"Scan a barcode\"", "Scan a barcode"),
            listOf("add_bar_voice", "ViewsListDetailView.swift", "\"Stop voice input\" : \"Add items by voice\"", "Add items by voice"),
            listOf("add_bar_stop_voice", "ViewsListDetailView.swift", "\"Stop voice input\"", "Stop voice input"),
            listOf("undo", "ViewsComponentsListDeletionUndo.swift", "var actionTitle: LocalizedStringKey = \"Undo\"", "Undo"),
            listOf("undo_available", "ViewsComponentsListDeletionUndo.swift", "\"\\(message). Undo available.\"", "%1\$s. Undo available."),
            listOf("item_deleted", "ViewsListDetailView.swift", "\"Deleted \\u{201C}\\(name)\\u{201D}\"", "Deleted “%1\$s”"),
            listOf("shopping_collect", "ViewsComponentsSwipeableRow.swift", ": \"Collect\")", "Collect"),
            listOf("shopping_uncollect", "ViewsComponentsSwipeableRow.swift", "\"Uncollect\"", "Uncollect"),
            // What a swipe reveals says the action's word too.
            listOf("shopping_collect", "ViewsComponentsSwipeableRow.swift", "Text(\"Collect\")", "Collect"),
            listOf("shopping_uncollect", "ViewsComponentsSwipeableRow.swift", "Text(\"Uncollect\")", "Uncollect"),
            listOf("countdown_its_time", "ViewsListEventSheet.swift", "\"It's time!\"", "It's time!"),
            listOf("countdown_label", "ViewsListEventSheet.swift", "\"Countdown: \\($0)\"", "Countdown: %1\$s"),
            listOf("countdown_reached", "ViewsListEventSheet.swift", "\"Event time reached\"", "Event time reached"),
            listOf("range_previous_month", "ViewsRangeCalendar.swift", ".accessibilityLabel(\"Previous Month\")", "Previous Month"),
            listOf("range_next_month", "ViewsRangeCalendar.swift", ".accessibilityLabel(\"Next Month\")", "Next Month"),
            listOf("range_first_day", "ViewsRangeCalendar.swift", "isFirst ? \"First day\"", "First day"),
            listOf("range_last_day", "ViewsRangeCalendar.swift", "isLast ? \"Last day\"", "Last day"),
            listOf("range_tap_last", "ViewsRangeCalendar.swift", "return \"Tap the last day\"", "Tap the last day"),
            listOf("range_tap_first", "ViewsRangeCalendar.swift", "return \"Tap the first day\"", "Tap the first day"),
        )

    @Test
    fun `component strings are the iOS strings`() {
        for ((name, file, swiftText, android) in table) {
            assertTrue("$name: $swiftText not in $file", swift(file).contains(swiftText))
            assertEquals(name, android, strings[name])
        }
    }

    /** The range calendar's identifiers (F2 §4.3) are the same on both, for the UI tests and screenshots that find it. */
    @Test
    fun `the range calendar's identifiers are the iOS identifiers`() {
        val ios = swift("ViewsRangeCalendar.swift")
        val android = java.io.File("src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/RangeCalendar.kt").readText()
        for (id in listOf("range-calendar", "range-caption", "range-previous-month", "range-next-month")) {
            assertTrue("$id isn't in the Swift", "\"$id\"" in ios)
            assertTrue("$id isn't a testTag", "\"$id\"" in android)
        }
        assertTrue(ios.contains(".accessibilityIdentifier(\"range-day-\\(day)\")"))
        assertTrue(android.contains(".testTag(\"range-day-\$day\")"))
    }

    @Test
    fun `undo windows and toast timing match the iOS source`() {
        assertTrue(
            swift(
                "ViewsComponentsListDeletionUndo.swift",
            ).contains("static let undoWindow: Duration = .seconds(${LIST_UNDO_WINDOW_MILLIS / 1000})"),
        )
        val detail = swift("ViewsListDetailView.swift")
        val deleteWithUndo = detail.substringAfter("private func deleteWithUndo").substringBefore("private func commitPendingDelete")
        // iOS's window is `undoWindow`: 4 s, which a DEBUG-only UI-test launch argument can widen (Android has no such switch).
        assertTrue(deleteWithUndo.contains("Task.sleep(for: .seconds(Self.undoWindow))"))
        val undoWindow = detail.substringAfter("private static var undoWindow: Double").substringBefore("\n    }\n")
        assertTrue(undoWindow.contains("return ${ITEM_UNDO_WINDOW_MILLIS / 1000}"))
        assertTrue(deleteWithUndo.contains("HapticFeedback.notification(.warning)"))
        val toast = detail.substringAfter("private func showTemplateToast").substringBefore("private func clearCollected")
        assertTrue(toast.contains("Task.sleep(for: .seconds(${MESSAGE_TOAST_MILLIS / 1000.0}))"))
        assertTrue(toast.contains("HapticFeedback.notification(.success)"))
        // The Undo bar's look (the app's one toast, `ToastBar`): radius 16, the accent's bold Undo, a 15% shadow 12 pt
        // soft, 4 pt down; a deleted list's Undo is `undo-delete`.
        val deletion = swift("ViewsComponentsListDeletionUndo.swift")
        val bar = deletion.substringAfter("struct ToastBar")
        for (text in listOf(
            "RoundedRectangle(cornerRadius: 16",
            ".shadow(color: .black.opacity(0.15), radius: 12, y: 4)",
            ".accessibilityIdentifier(actionIdentifier)",
            ".foregroundStyle(AppTheme.brand)",
            ".frame(minWidth: 44, minHeight: 44)",
        )) {
            assertTrue(text, bar.contains(text))
        }
        assertTrue(deletion.contains("ToastBar(message: pending.message, actionIdentifier: \"undo-delete\")"))
    }

    @Test
    fun `the countdown pill matches the iOS source`() {
        val pill = swift("ViewsListEventSheet.swift").substringAfter("struct CountdownPill").substringBefore("// MARK: - Card")
        for (text in listOf(
            "text == nil ? \"party.popper.fill\" : \"timer\"",
            ".font(.app(size: 12, weight: .semibold))",
            ".font(.appNumber(size: 14, weight: .semibold))",
            ".padding(.horizontal, 10)",
            ".padding(.vertical, 5)",
            ".glassPill(accent: accentColor, selected: true)",
            ".snappy(duration: 0.2)",
            "TimelineView(CountdownSchedule(date: date))",
            // Seconds except on the always-on display (`isLuminanceReduced`; Android has no such cadence).
            "@Environment(\\.isLuminanceReduced) private var luminanceReduced",
            "let showsSeconds = !luminanceReduced",
            // Spoken with its units spelled out, "Countdown: 5 hours, 12 minutes, 3 seconds".
            "EventText.spokenCountdown(to: date, now: context.date, showsSeconds: showsSeconds)",
            ".map { \"Countdown: \\($0)\" } ?? \"Event time reached\")",
            "if phase != .over {",
        )) {
            assertTrue(text, pill.contains(text))
        }
    }

    @Test
    fun `the flip clock matches the iOS source`() {
        val units = swift("UtilitiesFlipClock.swift")
        for (text in listOf(
            "case .days: return \"Days\"",
            "case .hours: return \"Hours\"",
            "case .minutes: return \"Minutes\"",
            "case .seconds: return \"Seconds\"",
            "static let flipDuration: TimeInterval = 0.35",
            "static let crossFadeDuration: TimeInterval = 0.25",
            "static let pulseWindow: TimeInterval = 10",
            "static let pulseScale: Double = 1.06",
            // ActivityKit's 8-hour limit; Android's notification keeps its final hour (EventCountdownWindow).
            "static let length: TimeInterval = 8 * 3_600",
            "var spokenText: String {",
            "return \"\\(group.value) \\(noun)\\(group.value == 1 ? \"\" : \"s\")\"",
            "FlipClockCard(id: \"\\(unit.rawValue).\\(digits.count - 1 - index)\", digit: digit)",
            "return remaining > 0 && remaining <= length",
            "if digits.count < 2 { digits.insert(0, at: 0) }",
        )) {
            assertTrue(text, units.contains(text))
        }
        val clock = swift("ViewsFlipClock.swift").substringAfter("private struct FlipClockFaceView").substringBefore("#Preview")
        for (text in listOf(
            "@ScaledMetric(relativeTo: .title) private var fontSize: CGFloat = 30",
            "CGSize(width: fontSize * 0.84, height: fontSize * 1.18)",
            "HStack(alignment: .top, spacing: 4)",
            "HStack(spacing: 3)",
            "VStack(spacing: fontSize * 0.2)",
            "@ScaledMetric(relativeTo: .caption2) private var captionSize: CGFloat = 11",
            "@ScaledMetric(relativeTo: .title) private var dotSize: CGFloat = 3",
            ".font(.app(size: captionSize, weight: .medium))",
            "Circle().frame(width: dotSize, height: dotSize)",
            "ForEach(group.cards) { card in",
            "CubicKeyframe(FlipClockMotion.pulseScale, duration: 0.12)",
            "CubicKeyframe(1, duration: 0.3)",
            ".environment(\\.layoutDirection, .leftToRight)",
            "Rectangle().fill(theme.separator).frame(height: 1)",
            ".foregroundStyle(theme.textTertiary)",
            "min(theme.chipRadius, 8)",
            "if theme.style == .ledger { shape.strokeBorder(theme.separator, lineWidth: 1) }",
            ".font(.appNumber(size: fontSize, weight: .semibold))",
            ".textCase(theme.capitalHeaders ? .uppercase : nil)",
            ".foregroundStyle(theme.textSecondary)",
            ".easeIn(duration: FlipClockMotion.flipDuration)",
            "let shade = 0.28 * sin(progress * .pi)",
            "top ? 0 : FlipClockInk.bottomShade",
            "rotation3DEffect(.degrees(-180 * progress)",
            "rotation3DEffect(.degrees(180 * (1 - progress))",
            "anchor: .bottom, perspective: 0.5",
            "anchor: .top, perspective: 0.5",
        )) {
            assertTrue(text, clock.contains(text))
        }
        val view = swift("ViewsFlipClock.swift").substringBefore("private struct FlipClockFaceView")
        for (text in listOf(
            ".accessibilityIdentifier(\"event-countdown\")",
            "private var accent: Color { FlipClockInk.digit(accentHex, style: style) }",
            "let showsSeconds = !luminanceReduced",
            "ViewThatFits(in: .horizontal) {",
            ".accessibilityLabel(\"Countdown: \\(face.spokenText)\")",
            "CountdownPill(date: date, accentColor: accent)",
            ".accessibilityLabel(\"Event time reached\")",
            "Text(\"It's time!\")",
            "HapticFeedback.notification(.success)",
            "if old == .upcoming && new == .celebrating { celebrate() }",
        )) {
            assertTrue(text, view.contains(text))
        }
    }

    @Test
    fun `the tab bar's tabs and New list match the iOS source`() {
        val kit = swift("ViewsComponentsStyleKit.swift")
        assertTrue(kit.contains(".accessibilityIdentifier(\"new-list\")"))
        assertTrue(kit.contains("HapticFeedback.impact(.light)"))
        // The tabs' words and icons are in one place for both bars (iOS `ShellTab`).
        val tabs = swift("UtilitiesShellTab.swift")
        ClearlistTab.entries.forEach { tab ->
            val name = tab.name.lowercase()
            assertTrue(name, tabs.contains("case .$name: \"${tab.symbol}\""))
            assertTrue(name, tabs.contains("case .$name: \"${tab.systemSymbol}\""))
        }
        assertTrue(swift("ContentView.swift").contains("Label(tab.title, systemImage: tab.systemBarIcon)"))
    }
}

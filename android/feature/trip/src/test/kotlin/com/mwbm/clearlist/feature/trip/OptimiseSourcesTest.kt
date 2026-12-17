package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Optimise Day's words, identifiers and limits against the Swift they come from (holiday plan M9a §4.3, §4.6, §5.3): the sheet
 * (ViewsOptimiseDaySheet.swift), the words and the apply and undo rules (ServicesDayOptimise.swift: `OptimiseText`, `DayOptimiseEdits`,
 * `DayOptimiseRunner`, `EtaCallQuota`, `EtaCallControls`) and the toolbar button (ViewsTripDayView.swift). A change on iOS fails here until
 * Android follows.
 */
class OptimiseSourcesTest {
    private val words: Map<String, String> by lazy { AndroidStrings.read() }

    private val ios: File get() = IosSources.clearlist

    private fun swift(file: String): String = File(ios, file).readText()

    private val sheet: String by lazy {
        swift(
            "ViewsOptimiseDaySheet.swift",
        ).let { it.substring(it.indexOf("struct OptimiseDaySheet: View")) }
    }

    private val services: String by lazy { swift("ServicesDayOptimise.swift") }

    private val kotlin: String by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    private val data: String by lazy {
        File("../../core/data/src/main/kotlin/com/mwbm/clearlist/core/data").let { dir ->
            listOf("TravelEtaStore.kt", "TravelMatrix.kt", "TravelCache.kt").joinToString("\n") { File(dir, it).readText() }
        }
    }

    @Test
    fun `the optimise header is title case`() {
        assertTrue("static let newOrder = \"New Order\"" in services)
        assertEquals("New Order", words["optimise_new_order"])
    }

    @Test
    fun `the words are iOS's`() {
        val expected =
            mapOf(
                "optimise_day" to ("static let title = \"Optimise Day\"" to "Optimise Day"),
                "optimise_loading" to ("static let loading = \"Checking travel times…\"" to "Checking travel times…"),
                "optimise_new_order" to ("static let newOrder = \"New Order\"" to "New Order"),
                "optimise_moved" to ("static let moved = \"Moved\"" to "Moved"),
                "plan_any_time" to ("static let anyTime = \"No time\"" to "No time"),
                "optimise_apply" to ("static let apply = \"Use This Order\"" to "Use This Order"),
                "optimise_keep" to ("static let keep = \"Keep Current Order\"" to "Keep Current Order"),
                "optimise_done" to ("static let done = \"Done\"" to "Done"),
                "optimise_already" to
                    (
                        "static let already = \"Your plans are already in the quickest order.\"" to
                            "Your plans are already in the quickest order."
                    ),
                "optimise_some_estimates" to
                    ("static let someEstimates = \"Some travel times are estimates.\"" to "Some travel times are estimates."),
                "optimise_changed_title" to ("static let changedTitle = \"The Day Changed\"" to "The Day Changed"),
                "optimise_changed_message" to
                    (
                        "static let changedMessage = \"Plans on this day changed while you were looking. Try again.\"" to
                            "Plans on this day changed while you were looking. Try again."
                    ),
            )
        for ((key, pair) in expected) {
            assertTrue("${pair.first} isn't in ServicesDayOptimise.swift", pair.first in services)
            assertEquals(pair.second, words[key])
        }
        val rules = "Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are."
        assertTrue("static let rules = \"$rules\"" in services)
        assertEquals(rules, words["optimise_rules"])
        val all = "Travel times aren't available right now, so this order uses straight-line estimates."
        assertTrue("static let allEstimates = \"$all\"" in services)
        assertEquals(all, words["optimise_all_estimates"])
        // The two with a duration in them, and the sheet's own Cancel and OK.
        assertTrue("\"Saves about \\(TripText.duration(minutes: seconds / 60)) of travel\"" in services)
        assertEquals("Saves about %1\$s of travel", words["optimise_saving"])
        assertTrue("\"New order saves about \\(TripText.duration(minutes: seconds / 60))\"" in services)
        assertEquals("New order saves about %1\$s", words["optimise_undo_message"])
        assertTrue("BarButton(\"Cancel\", systemImage: \"xmark\")" in sheet)
        // Cancel only while travel times load: then Use This Order, Keep Current Order or Done is the way out, on both.
        assertTrue("if run == nil {" in sheet)
        assertTrue("if (loading) {" in kotlin)
        assertEquals("Cancel", words["optimise_close"])
        assertTrue("Button(\"OK\")" in sheet)
        assertEquals("OK", words["optimise_changed_ok"])
        // The minutes are floored, in the headline and in the toast.
        assertTrue("saved / SECONDS_PER_MINUTE" in kotlin)
        // The row's spoken label: "n, name, time or no time" and ", moved".
        assertTrue("parts.append(time ?? anyTime.lowercased())" in services)
        assertTrue("(moved ? \", moved\" : \"\")" in services)
        assertTrue("time ?: anyTime.lowercase(Locale.ROOT)" in kotlin && "\", \${movedWord.lowercase(Locale.ROOT)}\"" in kotlin)
    }

    @Test
    fun `the identifiers are iOS's, each a testTag here`() {
        for (
        id in
        listOf(
            "optimise-close",
            "optimise-loading",
            "optimise-saving",
            "optimise-already",
            "optimise-apply",
            "optimise-cancel",
            "optimise-done",
            "optimise-rules",
            "optimise-estimates",
            "optimise-changed",
        )
        ) {
            assertTrue("$id isn't in ViewsOptimiseDaySheet.swift", ".accessibilityIdentifier(\"$id\")" in sheet)
            assertTrue("$id isn't a testTag", "\"$id\"" in kotlin)
        }
        assertTrue(".accessibilityIdentifier(\"optimise-sheet\")" in sheet)
        assertTrue("testTag(\"optimise-sheet\")" in kotlin)
        for (prefix in listOf("optimise-row-", "optimise-moved-")) {
            assertTrue("$prefix isn't in $sheet", ".accessibilityIdentifier(\"$prefix\\(plan.id)\")" in sheet)
            assertTrue("$prefix isn't a testTag", "\"$prefix\${plan.id}\"" in kotlin)
        }
        // The toolbar's More menu entry: its identifier, label and symbol, in the menu after Map and before Previous Day. It opens
        // the sheet's choice, so it ends in "…" (the sheet's title doesn't).
        val day = swift("ViewsTripDayView.swift")
        assertTrue("Label(\"Optimise Day…\", systemImage: \"wand.and.stars\")" in day)
        assertEquals("Optimise Day…", words["optimise_day_menu"])
        assertTrue(".accessibilityIdentifier(\"day-optimise\")" in day)
        assertTrue(
            day.indexOf("day-map\")") < day.indexOf("day-optimise\")") &&
                day.indexOf("day-optimise\")") < day.indexOf("day-more\")") &&
                day.indexOf("day-more\")") < day.indexOf("day-previous"),
        )
        val screen = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText()
        assertTrue("MenuEntry(optimiseTitle, \"wand.and.stars\", tag = \"day-optimise\")" in screen)
        assertTrue(
            screen.indexOf("day-map\")") < screen.indexOf("\"day-optimise\"") &&
                screen.indexOf("\"day-optimise\"") < screen.indexOf("testTag(\"day-more\")") &&
                screen.indexOf("testTag(\"day-more\")") < screen.indexOf("day-previous\""),
        )
        // The toast is the shrink toast's.
        assertTrue("trip-undo-message" in kotlin && "trip-undo\"" in kotlin)
        assertTrue("actions.undoOptimise" in screen)
    }

    @Test
    fun `the symbols and layout are iOS's`() {
        assertTrue("Image(systemName: \"arrow.up.arrow.down\")" in sheet)
        assertTrue("Symbol(\"arrow.up.arrow.down\"" in kotlin)
        assertTrue(".accessibilityHidden(true)" in sheet)
        // The saving is a 20 pt semibold header; "already" 17 pt semibold; footnotes 13 pt.
        assertTrue(".appFont(size: 20, weight: .semibold)" in sheet && "appText(20f, colors.text, FontWeight.SemiBold)" in kotlin)
        assertTrue(".appFont(size: 17, weight: .semibold)" in sheet && "appText(17f, colors.text, FontWeight.SemiBold)" in kotlin)
        assertTrue(".accessibilityAddTraits(.isHeader)" in sheet && "heading()" in kotlin)
        assertTrue(".appFont(size: 13)" in sheet && "appText(13f, colors.textSecondary)" in kotlin)
        // The buttons stack at accessibility sizes.
        assertTrue("typeSize.isAccessibilitySize" in sheet && "DayMapLayout.isAccessible(LocalDensity.current.fontScale)" in kotlin)
        // The sheet opens at medium and goes to large, but only at large at accessibility sizes (iOS 015eced6: medium showed no rows there).
        assertTrue(".presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])" in sheet)
        assertFalse(".presentationDetents([.medium, .large])" in sheet)
        assertTrue("if (accessible) listOf(SheetDetent.Large) else listOf(SheetDetent.Medium, SheetDetent.Large)" in kotlin)
        assertTrue("if (accessible) SheetDetent.Large else LocalStopSheetDetent.current" in kotlin)
        // The saving title and the buttons wrap rather than truncate (Android's BasicText wraps unless given maxLines; the sheet sets none).
        assertTrue(sheet.split("fixedSize(horizontal: false, vertical: true)").size - 1 >= 2)
        // Fixed plans' names are secondary; rows number the waypoints.
        assertTrue(".foregroundStyle(fixed ? .secondary : .primary)" in sheet)
        assertTrue("if (fixed) colors.textSecondary else colors.text" in kotlin)
        assertTrue("DayOptimise.isWaypoint(plan)" in sheet || "DayOptimise.isWaypoint" in sheet)
        assertTrue("DayOptimise::isWaypoint" in kotlin)
        // "Moved" is a movable plan whose position differs.
        assertTrue("DayOptimise.isMovable(plan) && before.indices.contains(index) && before[index] != id" in sheet)
        assertTrue("DayOptimise.isMovable(plan) && before.getOrNull(index) != id" in kotlin)
    }

    @Test
    fun `the button shows on iOS's rule`() {
        val day = swift("ViewsTripDayView.swift")
        assertTrue("canOptimise" in day)
        assertTrue("access.canEdit" in day && "DayOptimise.isEligible" in day)
        assertTrue("state.access.canEdit &&" in kotlin && "DayOptimise.isEligible(OptimiseEdits.plans(" in kotlin)
        assertTrue("day >= TripTime.localDate(now, state.zone(stop))" in kotlin)
    }

    @Test
    fun `the limits and the order of checks are iOS's`() {
        // 100 an hour, 500 a day, whole seconds, the same file name as iOS keeps in its caches folder.
        assertTrue("static let perHour = 100" in services && "static let perDay = 500" in services)
        assertTrue("PER_HOUR: Int = 100" in data && "PER_DAY: Int = 500" in data)
        assertTrue("travel-eta-quota-v1.json" in services && "\"travel-eta-quota-v1.json\"" in data)
        // 15 a minute, and the 15 s deadline.
        assertTrue(
            "static let perMinute = 15" in services &&
                "DEFAULT_LIMIT: Int = 15" in
                File("../../core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/TravelLogic.kt").readText(),
        )
        assertTrue("static let deadlineMs = 15_000" in services && "DEADLINE_MS: Long = 15_000" in data)
        // At most 12 calls of at most 10 destinations (MatrixPlan, from T1).
        assertTrue("MatrixPlan.batches(plans, missing: missing).send" in services && "MatrixPlan.batches(plans, missing).send" in data)
        // The checks before each chunk, in iOS's order: cancelled or signed out, gate, deadline, quota, budget, then spend and record.
        val ios = services.substring(services.indexOf("private func mayCall"))
        val order =
            listOf(
                "Task.isCancelled, isSignedIn()",
                "controls.isOpen(nowMs: nowMs)",
                "remaining > 0",
                "controls.quota.waitMs",
                "controls.budget.wait",
                "controls.budget.spend",
                "controls.quota.record",
                "controls.quota.save()",
            )
        assertEquals(order, order.sortedBy { ios.indexOf(it) })
        assertFalse(order.any { it !in ios })
        val android = data.substring(data.indexOf("private suspend fun mayCall"))
        val mine =
            listOf(
                "isActive || !isSignedIn()",
                "gate?.isOpen() == false",
                "remaining <= 0",
                "quota.waitMs",
                "budget.wait",
                "budget.spend",
                "quota.record",
                "quota.save()",
            )
        assertEquals(mine, mine.sortedBy { android.indexOf(it) })
        assertFalse(mine.any { it !in android })
        // A cached "no route" is missing; a 422 skips the chunk; the others stop.
        assertTrue("case .invalid:\n                break" in services || "case .invalid:" in services)
        assertTrue("EtaOutcome.Invalid -> continue" in data)
        // Departing: `departAt` for drive and transit only, now < departure <= now + 365 days.
        assertTrue("maxDepartSeconds = 365 * 86_400" in services && "MAX_DEPART_SECONDS = 365L * 86_400" in data)
    }

    @Test
    fun `apply and undo are iOS's`() {
        // The day is read again and refused unless the movable set is equal and every other plan keeps its index.
        assertTrue("a.movable == b.movable && a.fixed == b.fixed" in services)
        assertTrue("movable(before) == movable(now) && fixed(before) == fixed(now)" in data)
        // Only changed sort orders are written; undo restores plans still on the day, only where they differ, then normalises.
        assertTrue("guard let order = sortOrders[id], item.sortOrder != order else { continue }" in services)
        assertTrue("TripPlanEdits.normalize(day: undo.day, in: stop)" in services)
        assertTrue("TripPlanEdits.normalize(restored, undo.day)" in data)
        assertTrue("item.dayDate == undo.day && order != null && item.sortOrder != order" in data)
        // The undo holds every plan on the day.
        assertTrue("let current = Dictionary(all.map" in services && "sortOrders(items, day)" in data)
        // The toast shows for 5 seconds (the shrink toast's).
        assertTrue("UNDO_SECONDS = 5" in File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripViewModel.kt").readText())
    }
}

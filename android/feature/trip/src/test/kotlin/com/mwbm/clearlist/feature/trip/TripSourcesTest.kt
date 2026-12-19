package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The trip screens' words and identifiers against the Swift they come from (holiday plan M5: ViewsTripRootView.swift,
 * ViewsTripOverviewView.swift, ViewsStopAgendaView.swift, ViewsTripDayView.swift, ViewsPlanCard.swift, ViewsStopDetailsSheet.swift,
 * ViewsAddToTripSheet.swift, ViewsComponentsListKinds.swift), so a change on iOS fails here until Android follows: each string, each
 * accessibility identifier (every one is in the Swift and in a testTag here) and the Trip kind.
 */
class TripSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private val ios: File get() = IosSources.clearlist

    private fun swift(file: String): String = File(ios, file).readText()

    private val kotlin: String by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    private val root = "ViewsTripRootView.swift"
    private val overview = "ViewsTripOverviewView.swift"
    private val agenda = "ViewsStopAgendaView.swift"
    private val day = "ViewsTripDayView.swift"
    private val card = "ViewsPlanCard.swift"
    private val stop = "ViewsStopDetailsSheet.swift"
    private val addToTrip = "ViewsAddToTripSheet.swift"
    private val tripBills = "UtilitiesTripBills.swift"
    private val engine = "ServicesSharedListSyncEngine.swift"

    /** Each string: its name, the Swift file, the Swift text there (as the source writes it), and the Android text. */
    private val table =
        listOf(
            listOf("trip_reorder_done", root, "Button(\"Done\") { withAnimation { reordering = false } }", "Done"),
            listOf(
                "trip_delete_stop",
                root,
                "Button(\"Delete Stop\", role: .destructive) { if let stop = stopToDelete { delete(stop) } }",
                "Delete Stop",
            ),
            listOf("trip_cancel", root, "Button(\"Cancel\", role: .cancel) {}", "Cancel"),
            listOf("now_next_directions", day, "Text(\"Directions\").foregroundStyle(theme.text)", "Directions"),
            listOf("now_next_directions_to", day, ".accessibilityLabel(\"Directions to \\(pin.name)\")", "Directions to %1\$s"),
            listOf("trip_delete_stop_title", root, "\"Delete “\\(\$0.name)”?\"", "Delete “%1\$s”?"),
            listOf(
                "trip_delete_stop_shared",
                root,
                "\"Its plans and sub-stops are deleted for everyone on the trip.\"",
                "Its plans and sub-stops are deleted for everyone on the trip.",
            ),
            listOf("trip_delete_stop_personal", root, "\"Its plans and sub-stops are deleted.\"", "Its plans and sub-stops are deleted."),
            listOf("trip_move_out", root, ".alert(\"Move Out of Trip\"", "Move Out of Trip"),
            // The menus' Move Out of Trip and Delete Stop only ask to confirm (an alert, a dialog), so no "…" (house style §21): one
            // string each for the entry and the alert's title or the dialog's button.
            listOf(
                "trip_move_out",
                root,
                "Label(\"Move Out of Trip\", systemImage: \"rectangle.portrait.and.arrow.right\")",
                "Move Out of Trip",
            ),
            listOf(
                "trip_move_out",
                overview,
                "Label(\"Move Out of Trip\", systemImage: \"rectangle.portrait.and.arrow.right\")",
                "Move Out of Trip",
            ),
            listOf("trip_delete_stop", root, "label: { Label(\"Delete Stop\", systemImage: \"trash\") }", "Delete Stop"),
            listOf("trip_delete_stop", overview, "label: { Label(\"Delete Stop\", systemImage: \"trash\") }", "Delete Stop"),
            listOf("trip_move_out_confirm", root, "Button(\"Move Out\")", "Move Out"),
            listOf("trip_move_out_failed_title", root, ".alert(\"Couldn't Move the Stop\"", "Couldn't Move the Stop"),
            listOf(
                "trip_move_out_offline",
                tripBills,
                "static let offline = \"Connect to the internet to move a stop out of a shared trip.\"",
                "Connect to the internet to move a stop out of a shared trip.",
            ),
            listOf(
                "trip_move_out_has_bills",
                engine,
                "return \"This stop has bills, so it can't move out of the trip.\"",
                "This stop has bills, so it can't move out of the trip.",
            ),
            listOf("trip_first_stop_move", root, "Button(\"Move Plans\")", "Move Plans"),
            listOf("trip_first_stop_keep", root, "Button(\"Keep Them in the Trip\", role: .cancel) {}", "Keep Them in the Trip"),
            listOf("stop_details_menu", root, "node.isStop ? \"Stop Details…\" : \"Trip Details…\"", "Stop Details…"),
            listOf("trip_details_menu", root, "node.isStop ? \"Stop Details…\" : \"Trip Details…\"", "Trip Details…"),
            // The sheet's own title keeps the plain words.
            listOf("stop_details", stop, "return node.isStop ? \"Stop Details\" : \"Trip Details\"", "Stop Details"),
            listOf("trip_details", stop, "return node.isStop ? \"Stop Details\" : \"Trip Details\"", "Trip Details"),
            listOf("trip_reorder_stops", root, "Label(\"Reorder Stops\", systemImage: \"arrow.up.arrow.down.circle\")", "Reorder Stops"),
            listOf("settings_shift_later", root, "Label(\"Shift Later Plans\", systemImage: \"arrow.right.to.line\")", "Shift Later Plans"),
            listOf("trip_activity", root, "Label(\"Activity\", systemImage: \"clock.arrow.circlepath\")", "Activity"),
            listOf("trip_turn_back", root, "Label(\"Turn Back into a List\", systemImage: \"list.bullet\")", "Turn Back into a List"),
            listOf("trip_scan_bill", root, "Label(\"Scan Bill…\", systemImage: \"person.2.crop.square.stack\")", "Scan Bill…"),
            listOf("trip_bills", root, "Label(\"Bills (\\(count))\", systemImage: \"list.bullet.rectangle\")", "Bills (%1\$d)"),
            // M8 §9.2: the trip's More menu holds Add Expense and Balances beside the bills.
            listOf("trip_add_expense", root, "Label(\"Add Expense…\", systemImage: \"plus.circle\")", "Add Expense…"),
            listOf("trip_balances", root, "Label(\"Balances\", systemImage: \"arrow.left.arrow.right\")", "Balances"),
            listOf("trip_mute_alerts", root, "Label(alertsMuted ? \"Unmute Alerts\" : \"Mute Alerts\"", "Mute Alerts"),
            listOf("trip_unmute_alerts", root, "Label(alertsMuted ? \"Unmute Alerts\" : \"Mute Alerts\"", "Unmute Alerts"),
            listOf("trip_alerts_muted", root, "\"Alerts muted for this trip\"", "Alerts muted for this trip"),
            listOf("trip_alerts_on", root, "\"Alerts back on for this trip\"", "Alerts back on for this trip"),
            listOf(
                "trip_alerts_failed",
                root,
                "show(toast: \"Couldn't change alerts. Check your connection.\", systemImage: \"exclamationmark.triangle\")",
                "Couldn't change alerts. Check your connection.",
            ),
            listOf("trip_undo", root, "var action: LocalizedStringKey = \"Undo\"", "Undo"),
            // The undo toast's announcement (house style 12), the list screens' "… Undo available." with the toast's own action.
            listOf(
                "trip_toast_available",
                root,
                "AccessibilityNotification.Announcement(\"\\(message). \\(action) available.\").post()",
                "%1\$s. %2\$s available.",
            ),
            listOf("trip_countdown_label", overview, "Text(\"until the trip\")", "until the trip"),
            listOf("trip_progress", overview, "Text(\"Day \\(day) of \\(total)\")", "Day %1\$d of %2\$d"),
            listOf(
                "trip_add_stop",
                overview,
                "Label(node.isStop ? \"Add Sub-stop\" : \"Add Stop\", systemImage: \"plus.circle.fill\")",
                "Add Stop",
            ),
            listOf("trip_owner_only", overview, "Text(\"Only the trip's owner can add stops.\")", "Only the trip's owner can add stops."),
            listOf("trip_not_in_stop", overview, "Text(\"Not in a Stop\")", "Not in a Stop"),
            listOf("stop_card_hint", overview, ".accessibilityHint(\"Opens the stop\")", "open the stop"),
            listOf("stop_details_menu", overview, "Label(\"Stop Details…\", systemImage: \"info.circle\")", "Stop Details…"),
            listOf(
                "trip_add_substop_menu",
                root,
                "Label(node.isStop ? \"Add Sub-stop…\" : \"Add Stop…\", systemImage: \"plus\")",
                "Add Sub-stop…",
            ),
            listOf(
                "trip_add_stop_menu",
                root,
                "Label(node.isStop ? \"Add Sub-stop…\" : \"Add Stop…\", systemImage: \"plus\")",
                "Add Stop…",
            ),
            listOf("trip_add_substop_menu", overview, "Label(\"Add Sub-stop…\", systemImage: \"plus\")", "Add Sub-stop…"),
            // The overview's button on a stop (a button, not a menu entry: no "…").
            listOf(
                "trip_add_substop",
                overview,
                "Label(node.isStop ? \"Add Sub-stop\" : \"Add Stop\", systemImage: \"plus.circle.fill\")",
                "Add Sub-stop",
            ),
            listOf("trip_move_up", overview, "Label(\"Move Up\", systemImage: \"arrow.up\")", "Move Up"),
            listOf("trip_move_down", overview, "Label(\"Move Down\", systemImage: \"arrow.down\")", "Move Down"),
            listOf("trip_move_stop_up", overview, ".accessibilityLabel(\"Move \\(stop.name) Up\")", "Move %1\$s Up"),
            listOf("trip_move_stop_down", overview, ".accessibilityLabel(\"Move \\(stop.name) Down\")", "Move %1\$s Down"),
            listOf("stop_ideas", agenda, "Text(\"Ideas\")", "Ideas"),
            listOf(
                "stop_ideas_empty",
                agenda,
                "Text(\"Ideas without a day go here. Drag one onto a day to plan it.\")",
                "Ideas without a day go here. Drag one onto a day to plan it.",
            ),
            listOf(
                "stop_ideas_label",
                agenda,
                ".accessibilityLabel(byVotes ? \"Ideas, \\(count), most votes first\" : \"Ideas, \\(count)\")",
                "Ideas, %1\$d",
            ),
            listOf(
                "stop_ideas_label_by_votes",
                agenda,
                ".accessibilityLabel(byVotes ? \"Ideas, \\(count), most votes first\" : \"Ideas, \\(count)\")",
                "Ideas, %1\$d, most votes first",
            ),
            listOf("stop_ideas_by_votes", agenda, "Text(\"Most votes first\")", "Most votes first"),
            listOf("plan_vote", card, ".accessibilityLabel(\"Vote\")", "Vote"),
            listOf(
                "plan_vote",
                card,
                "Label(vote.tally.mine ? \"Remove Vote\" : \"Vote\", systemImage: vote.tally.mine ? \"hand.thumbsup.fill\" : \"hand.thumbsup\")",
                "Vote",
            ),
            listOf(
                "plan_vote_remove",
                card,
                "Label(vote.tally.mine ? \"Remove Vote\" : \"Vote\", systemImage: vote.tally.mine ? \"hand.thumbsup.fill\" : \"hand.thumbsup\")",
                "Remove Vote",
            ),
            listOf("day_empty", agenda, "Text(\"Nothing planned\")", "Nothing planned"),
            listOf("day_chip_hint", agenda, ".accessibilityHint(\"Shows the day\")", "show the day"),
            listOf("day_open", agenda, ".accessibilityLabel(\"Open Day \\(number)\")", "Open Day %1\$d"),
            listOf("day_open_action", agenda, ".accessibilityAction(named: \"Open Day\", onOpen)", "Open Day"),
            listOf("stop_no_dates", agenda, "Text(\"Add dates to plan by day\")", "Add dates to plan by day"),
            listOf("stop_add_dates", agenda, "Button(\"Add Dates\") { actions.editStop(node) }", "Add Dates"),
            listOf("trip_empty_title", agenda, "Text(\"Where and when?\")", "Where and when?"),
            listOf(
                "trip_empty_message",
                agenda,
                "Text(\"Add the trip's place and dates, then plan by day or add stops.\")",
                "Add the trip's place and dates, then plan by day or add stops.",
            ),
            listOf("trip_add_details", agenda, "Button(\"Add Dates and Place\") { actions.editStop(node) }", "Add Dates and Place"),
            listOf("day_previous", day, ".accessibilityLabel(\"Previous Day\")", "Previous Day"),
            listOf("day_next", day, ".accessibilityLabel(\"Next Day\")", "Next Day"),
            listOf("day_free_time", day, "Text(\"\\(TripText.duration(minutes: minutes)) free\")", "%1\$s free"),
            listOf("day_add_plan", day, "placeholder: \"Add a plan…\"", "Add a plan…"),
            // The add bar's time says "No Time", as the plan card's picker does (house style: one word for a plan without a time).
            listOf("plan_no_time", day, "Text(minute.map(timeText) ?? \"No Time\")", "No Time"),
            listOf("plan_no_time", day, "Button(\"No Time\") { minute = nil; showTime = false }", "No Time"),
            listOf("day_time_none", day, "\"Time, no time\"", "Time, no time"),
            // The trip's Share is labelled as a list's, with the trip's noun (TC10).
            listOf(
                "trip_share",
                root,
                ".accessibilityLabel(root.isSharedRemotely ? \"Manage shared trip\" : \"Share trip\")",
                "Share trip",
            ),
            listOf(
                "trip_manage_share",
                root,
                ".accessibilityLabel(root.isSharedRemotely ? \"Manage shared trip\" : \"Share trip\")",
                "Manage shared trip",
            ),
            listOf("swipe_not_done", day, "Label(item.isChecked ? \"Not Done\" : \"Done\"", "Not Done"),
            listOf("plan_done", card, ".accessibilityLabel(item.isChecked ? \"Done\" : \"Not done\")", "Done"),
            listOf("plan_not_done", card, ".accessibilityLabel(item.isChecked ? \"Done\" : \"Not done\")", "Not done"),
            listOf("menu_view_details", card, "Label(\"View Details\", systemImage: \"info.circle\")", "View Details"),
            listOf("plan_move_earlier", card, "Label(\"Move Earlier\", systemImage: \"arrow.up\")", "Move Earlier"),
            listOf("plan_move_later", card, "Label(\"Move Later\", systemImage: \"arrow.down\")", "Move Later"),
            listOf("plan_move_to_today", card, "Label(\"Move to Today\", systemImage: \"sun.max\")", "Move to Today"),
            // Move to Day and Move to Stop are submenus, so no "…".
            listOf("plan_move_to_day", card, "Label(\"Move to Day\", systemImage: \"calendar\")", "Move to Day"),
            listOf("plan_move_to_ideas", card, "Label(\"Move to Ideas\", systemImage: \"lightbulb\")", "Move to Ideas"),
            listOf("trip_today_in", overview, "Text(\"Today in \\(today.name)\")", "Today in %1\$s"),
            listOf("trip_today_hint", overview, ".accessibilityHint(\"Opens today's stop\")", "open today's stop"),
            listOf("plan_set_time", card, "Label(\"Set Time…\", systemImage: \"clock\")", "Set Time…"),
            listOf("plan_no_time", card, "Button(\"No Time\")", "No Time"),
            listOf("plan_change_time", card, "\"Change time, \\(TripText.time(start, zone: zone))\"", "Change time, %1\$s"),
            listOf(
                "plan_move_to_stop",
                card,
                "Label(ItemMove.stopTitle(asCopy: actions.movesAsCopy), systemImage: \"arrow.right.circle\")",
                "Move to Stop",
            ),
            listOf("plan_move_to_action", card, "Button(\"Move to \\(TripText.headerDate(day))\")", "Move to %1\$s"),
            listOf("plan_delete", card, "Label(\"Delete\", systemImage: \"trash\")", "Delete"),
            listOf("stop_name", stop, "TextField(\"Name\", text: \$name)", "Name"),
            listOf("stop_place", stop, "Section(\"Place\")", "Place"),
            listOf("stop_dates_toggle", stop, "Toggle(\"Add Dates\", isOn: \$hasDates)", "Add Dates"),
            listOf(
                "stop_add",
                stop,
                "BarButton(node == nil ? \"Add\" : \"Done\", systemImage: node == nil ? \"plus\" : \"checkmark\")",
                "Add",
            ),
            listOf("event_find_on_map", stop, "Label(\"Find on Map\", systemImage: \"magnifyingglass\")", "Find on Map"),
            listOf("trip_add_stay", root, "Label(\"Add Stay…\", systemImage: \"bed.double\")", "Add Stay…"),
            listOf("stay_title", stop, "if stayFrom != nil { return \"Add Stay\" }", "Add Stay"),
            listOf(
                "stay_note",
                stop,
                "Text(\"Adds a check-in on the first day and a check-out on the last.\")",
                "Adds a check-in on the first day and a check-out on the last.",
            ),
            listOf("stay_outside", stop, "Text(\"Pick nights within this stop's days.\")", "Pick nights within this stop's days."),
            listOf("stay_stop", stop, "Picker(\"Stop\", selection: stayLegSelection)", "Stop"),
            // F7 §2: the suggestion says why, and another stop is in plain sight.
            listOf(
                "stay_suggested_near",
                stop,
                "Text(\"Suggested because the hotel is \\(distance) from \\(stayLeg.name). Tap it to confirm.\")",
                "Suggested because the hotel is %1\$s from %2\$s. Tap it to confirm.",
            ),
            listOf(
                "stay_suggested_named",
                stop,
                "Text(\"Suggested because the hotel's name or address mentions \\(leg). Tap it to confirm.\")",
                "Suggested because the hotel's name or address mentions %1\$s. Tap it to confirm.",
            ),
            listOf(
                "stay_suggested",
                stop,
                "Text(\"A suggestion to start from. Tap it to confirm.\")",
                "A suggestion to start from. Tap it to confirm.",
            ),
            listOf("stay_stop_other", stop, "Text(\"Pick Another Stop…\")", "Pick Another Stop…"),
            listOf("stay_confirm_hint", stop, ".accessibilityHint(\"Confirms the suggested stop\")", "confirm the suggested stop"),
            listOf("stay_suggested_state", stop, ".accessibilityValue(Text(\"Suggested\"))", "Suggested"),
            listOf(
                "stay_far",
                stop,
                "Text(\"This hotel isn't near any of the trip's stops.\")",
                "This hotel isn't near any of the trip's stops.",
            ),
            // F8 §1, §4: from a stay of the user's, and a confirmation's Undo.
            listOf(
                "stay_suggested_near_stay",
                stop,
                "Text(\"Suggested because the hotel is \\(distance) from \\(stay), your stay in \\(leg). Tap it to confirm.\")",
                "Suggested because the hotel is %1\$s from %2\$s, your stay in %3\$s. Tap it to confirm.",
            ),
            listOf("stay_stop_confirmed", stop, "Text(\"\\(stayLeg.name) confirmed.\")", "%1\$s confirmed."),
            listOf("trip_undo", stop, "Button(action: undoStayConfirmation) { Text(\"Undo\")", "Undo"),
            listOf("stay_undo_hint", stop, ".accessibilityHint(\"Makes the stop a suggestion again\")", "make the stop a suggestion again"),
            listOf("trip_next_stay_message", root, "TripUndoToast(message: \"Stay added. Next: \\(nextStay)\"", "Stay added. Next: %1\$s"),
            listOf("trip_next_stay", root, "action: \"Add Next Stay\"", "Add Next Stay"),
            listOf("list_add_to_trip_title", addToTrip, ".navigationTitle(\"Add to Trip\")", "Add to Trip"),
            listOf("list_add_to_trip_none", addToTrip, "ContentUnavailableView(\"No Trips Yet\"", "No Trips Yet"),
            listOf(
                "list_add_to_trip_none_message",
                addToTrip,
                "description: Text(\"Make a list a trip first, then add lists to it.\")",
                "Make a list a trip first, then add lists to it.",
            ),
        )

    @Test
    fun `the trip strings are iOS's words`() {
        for ((name, file, source, text) in table) {
            assertTrue("$name: `$source` isn't in $file", source in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    /**
     * The strip's Ideas and All chips (F1 §1.1), scoped to `DayStrip` and `StripChip`: captions, labels, hints, symbols and
     * identifiers, in the order iOS lays them out (Ideas, the days, All), and the hint the day chip now reads.
     */
    @Test
    fun `the strip's Ideas and All chips are iOS's`() {
        val source = swift(agenda)
        val strip = source.substringAfter("struct DayStrip: View").substringBefore("struct StripChip: View")
        val chip = source.substringAfter("struct StripChip: View").substringBefore("struct DayChip: View")
        val dayChip = source.substringAfter("struct DayChip: View").substringBefore("struct DayHeader")
        for (piece in listOf(
            "StripChip(caption: \"Ideas\", big: .text(\"\\(ideaCount)\"), symbol: \"lightbulb\"",
            "label: \"Ideas, \\(ideaCount)\"",
            "hint: \"Shows the ideas\", identifier: \"day-chip-ideas\"",
            "StripChip(caption: \"All\", big: .symbol(\"list.bullet\"), symbol: nil",
            "label: \"All Days\", hint: \"Shows the full itinerary\", identifier: \"day-chip-all\"",
        )) {
            assertTrue("`$piece` isn't in DayStrip", piece in strip)
        }
        assertTrue(
            "Ideas, the days, All",
            strip.indexOf(
                "day-chip-ideas",
            ) < strip.indexOf("ForEach(days") &&
                strip.indexOf("ForEach(days") < strip.indexOf("day-chip-all"),
        )
        assertTrue("All isn't a drop target", "canDrop: false, label: \"All Days\"" in strip)
        assertTrue(
            "the chip's selected and button traits",
            ".accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)" in chip,
        )
        assertTrue(".accessibilityHint(\"Shows the day\")" in dayChip)
        assertEquals("Ideas", strings["stop_ideas"])
        assertEquals("Ideas, %1\$d", strings["stop_ideas_label"])
        assertEquals("All", strings["stop_chip_all"])
        assertEquals("All Days", strings["stop_chip_all_label"])
        assertEquals("show the ideas", strings["stop_chip_ideas_hint"])
        assertEquals("show the full itinerary", strings["stop_chip_all_hint"])
        for (tag in listOf("day-chip-ideas", "day-chip-all")) assertTrue("$tag isn't a testTag", "\"$tag\"" in kotlin)
        // The symbols the chips draw are in the sheet's drawable map.
        for (symbol in listOf("lightbulb", "list.bullet")) assertTrue("$symbol isn't drawn", "\"$symbol\"" in kotlin)
    }

    /** TC10, TC13: the trip's Share draws the list's symbols, and the Day add bar's time button starts with a clock. */
    @Test
    fun `the trip's Share uses the list's symbols and the add bar's time shows a clock, on both`() {
        assertTrue("systemImage: root.isSharedRemotely ? \"person.2\" : \"square.and.arrow.up\"" in swift(root))
        assertTrue("if (root.isSharedRemotely) \"person.2\" else \"square.and.arrow.up\"" in kotlin)
        assertTrue(Regex("""Image\(systemName: "clock"\)\s+Text\(minute\.map\(timeText\) \?\? "No Time"\)""").containsMatchIn(swift(day)))
        assertTrue("Symbol(\"clock\", 14f, colors.text)\n                BasicText(timeText ?: noTime" in kotlin)
    }

    /** Every identifier of design §6.4, in the Swift views and as a testTag here. */
    @Test
    fun `every accessibility identifier is iOS's and a testTag here`() {
        val views = listOf(root, overview, agenda, day, card, stop, addToTrip).joinToString("\n") { swift(it) }
        val identifiers =
            listOf(
                "trip-share",
                "trip-more",
                "trip-details",
                "trip-turn-back",
                "trip-move-out",
                "trip-undo",
                "trip-undo-message",
                "trip-mute",
                "trip-toast",
                "list-scan-bill",
                "list-bills",
                "trip-overview",
                "trip-header",
                "trip-countdown",
                "trip-progress",
                "trip-weather",
                "trip-add-stop",
                "trip-owner-only",
                "trip-not-in-stop",
                "trip-empty",
                "trip-add-details",
                "stop-agenda",
                "stop-ideas",
                "stop-ideas-sorted",
                "day-chip-ideas",
                "day-chip-all",
                "stop-add-dates",
                "day-strip",
                "add-plan",
                "trip-day",
                "day-previous",
                "day-next",
                "day-now-next",
                "day-add-plan",
                "day-add-time",
                "day-add-any-time",
                "day-add-time-done",
                "day-more",
                "stop-name",
                "stop-place",
                "stop-place-remove",
                "stop-dates-toggle",
                "stop-save",
                "stop-details-sheet",
                "plan-time-picker",
                "plan-time-none",
                "plan-time-done",
                "idea-suggestions",
                "trip-today",
                "now-next-directions",
                "trip-add-stay",
                "stay-note",
                "stay-outside",
                "stay-stop",
                "stay-stop-suggested",
                "stay-stop-other",
                "stay-far",
                "stay-stop-confirmed",
                "stay-stop-undo",
                "trip-next-stay",
            )
        for (id in identifiers) {
            assertTrue("$id isn't in the Swift", "\"$id\"" in views)
            assertTrue("$id isn't a testTag", "\"$id\"" in kotlin)
        }
        // The identifiers with an id or a date in them.
        for (prefix in listOf(
            "stop-card-",
            "day-chip-",
            "day-header-",
            "day-open-",
            "day-empty-",
            "day-free-",
            "day-page-",
            "plan-check-",
            "plan-overlap-",
            "plan-time-",
            "plan-",
            "add-to-trip-",
        )) {
            assertTrue("$prefix… isn't in the Swift", "accessibilityIdentifier(\"$prefix" in views)
            assertTrue("$prefix… isn't a testTag", "\"$prefix" in kotlin)
        }
        // The idea chips' prefix is a parameter since F4 §3, so the empty day's chips can have their own.
        assertTrue("var chipPrefix = \"idea-suggestion-\"" in views)
        assertTrue(".accessibilityIdentifier(\"\\(chipPrefix)" in views)
        assertTrue("chipTag: String = \"idea-suggestion-\"" in kotlin)
    }

    /**
     * Itinerary first (docs/plans/designs/F4-itinerary-first.md): today in the stop's agenda starts with Now and next, whose Directions
     * goes to the "Next" plan's pin, and a single empty day offers its ideas to people who can edit, under identifiers of its own.
     */
    @Test
    fun `the itinerary-first pieces are iOS's`() {
        val agendaSwift = swift(agenda)
        val daySwift = swift(day)
        assertTrue("if day == today && plans.contains(where: { \$0.startAt != nil && !\$0.isCrossedOut }) {" in agendaSwift)
        assertTrue("NowNextBanner(plans:" in agendaSwift)
        assertTrue("if (day == today && plans.any { it.startAt != null && !it.isCrossedOut }) add(AgendaRow.NowNext(day))" in kotlin)
        assertTrue("TripNowNext.directions(result, pins: pins)" in daySwift)
        assertTrue("TripNowNext.directions(result, pins)" in kotlin)
        assertTrue("DayMap.appleMaps(to: pin.point, mode: pin.modeIn)" in daySwift)
        assertTrue("DayMap.googleMaps(pin.point, pin.modeIn)" in kotlin)
        for (snippet in listOf(
            "ideas: access.canEdit ? ideas : []",
            "identifier: \"day-ideas-\\(day)\"",
            "chipPrefix: \"day-idea-\\(day)-\"",
        )) {
            assertTrue("$snippet isn't in the Swift", snippet in agendaSwift)
        }
        for (snippet in listOf(
            "if (access.canEdit) IdeaSuggestions.pick(\"\", ideas) else emptyList()",
            "view is StopAgendaSelection.Day && offered.isNotEmpty()",
            "tag = \"day-ideas-\${row.day}\"",
            "chipTag = \"day-idea-\${row.day}-\"",
        )) {
            assertTrue("$snippet isn't in the Kotlin", snippet in kotlin)
        }
    }

    /**
     * Trip setup (docs/plans/designs/F5-trip-setup.md): Add Stay is offered where iOS offers it (a node without stops that has a
     * night), the sheet opens on iOS's proposals (Add Stop to the parent's last day, else three days; Add Stay from the last
     * check-out), Add needs iOS's nights, and Done on the add bar keeps the keyboard after a plan as iOS's Return does.
     */
    @Test
    fun `the trip setup pieces are iOS's`() {
        val rootSwift = swift(root)
        val overviewSwift = swift(overview)
        val stopSwift = swift(stop)
        val agendaSwift = swift(agenda)
        assertTrue("TripTree.children(of: node.id, in: lists).isEmpty && TripTree.days(of: node, in: lists).count >= 2" in rootSwift)
        assertTrue("children(node.id).isEmpty() && days(node).size >= 2" in kotlin)
        assertTrue("if TripSheet.offersStay(node, in: lists) {" in rootSwift)
        assertTrue("if (access.canEdit && state.offersStay(node)) {" in kotlin)
        assertTrue("if TripSheet.offersStay(stop, in: lists) {" in overviewSwift)
        assertTrue("if (state.offersStay(stop)) add(MenuEntry(addStay, \"bed.double\")" in kotlin)
        for (snippet in listOf(
            "if let parentLast = parentDays.last, parentLast >= first {",
            "last = TripTime.addingDays(2, to: first) ?? first",
            "range = DateRangePick(first: first, last: last, proposed: true)",
            "range = TripStay.proposal(stopDays: stayDays, plans: plans) ?? DateRangePick()",
            "TripStay.canAdd(range, stopDays: stayDays)",
            "if range.saved != nil, !TripStay.isInside(range, stopDays: stayDays) {",
        )) {
            assertTrue("$snippet isn't in the Swift", snippet in stopSwift)
        }
        for (snippet in listOf(
            "val last = if (parentLast != null && parentLast >= first) parentLast else threeDays",
            "StopFormStart(\"\", null, true, first, last, proposed = true)",
            "leg?.let { TripStay.proposal(days(it), items(it.id).map { plan -> plan.name to plan.dayDate }) }",
            // F6 §2 put the leg's checks between the two; the F6 pins have the whole condition.
            "name.isNotBlank() && stayLeg != null && !stayPick.isSuggestion && TripStay.canAdd(range, stayDays)",
            "range.saved != null && !TripStay.isInside(range, stayDays)",
        )) {
            assertTrue("$snippet isn't in the Kotlin", snippet in kotlin)
        }
        assertTrue(".onSubmit { if onSubmit() { focused = true } }" in agendaSwift)
        assertTrue("KeyboardActions(onDone = { if (!onSubmit()) focusManager.clearFocus() })" in kotlin)
    }

    /**
     * A stay finds its leg (docs/plans/designs/F6-stay-finds-its-leg.md): Add Stay is offered on a node with a leg below it too,
     * the legs are the whole trip's in iOS's order with iOS's points, and the sheet opens on iOS's leg. The app only suggests:
     * the hotel's leg, or the trip's first with nights left, shows greyed with an empty check (the nights following unless
     * tapped), Add waits for a tap that confirms it, touch and hold picks another, and the footer's notes show when iOS's do.
     */
    @Test
    fun `a stay's leg is suggested and confirmed as iOS's is`() {
        val rootSwift = swift(root)
        val stopSwift = swift(stop)
        for (snippet in listOf(
            "isStayLeg(node, in: lists) || TripTree.descendants(of: node.id, in: lists).contains { isStayLeg($0, in: lists) }",
            "return legs.sorted { ($0.first, $0.order) < ($1.first, $1.order) }.map { $0.leg }",
            "if let place = node.effectivePlace {",
            "current = node.parentListID.flatMap { byID[$0] }",
        )) {
            assertTrue("$snippet isn't in the Swift", snippet in rootSwift)
        }
        for (snippet in listOf(
            "return TripSheet.stayLegs(under: TripTree.root(of: stayFrom, in: lists) ?? stayFrom, in: lists)",
            "return TripStay.Pick.opening(from: stop.id.uuidString, legs: legs)",
            // F7 §3: picked in init, so the Find a Place pushed at once looks near it from its first search.
            "_stayPick = State(initialValue: Self.openingPick(from: stop, in: lists))",
            "let next = stayPick.hotel(TripStay.leg(for: hotel, among: legs, current: stayPick.chosen ?? stayPick.leg))",
            "if moved, range.proposed || range.saved == nil { proposeNights() }",
            "return named && stayLeg != nil && !stayPick.isSuggestion && TripStay.canAdd(range, stopDays: stayDays)",
            "if stayPick.isSuggestion, let stayLeg {",
            "} else if stayLegs.count >= 2 {",
            "stayPick = stayPick.confirmed()",
            "stayPick = stayPick.choosing(id.uuidString)",
            "Image(systemName: \"checkmark.circle\").foregroundStyle(.secondary)",
            "if stayPick.byHotel, let place {",
            "if stayFrom != nil { followHotel(nil) }",
            "if moved, range.proposed || range.saved == nil || !TripStay.isInside(range, stopDays: days) { proposeNights() }",
            "if let match = stayMatch, match.far {",
            "if let stayFrom { return TripTree.zone(of: stayLeg ?? stayFrom, in: lists) }",
            "if let stayLeg { saveStay(in: stayLeg) }",
        )) {
            assertTrue("$snippet isn't in the Swift", snippet in stopSwift)
        }
        for (snippet in listOf(
            "isStayLeg(node) || TripTree.descendants(node.id, lists).any { isStayLeg(it) }",
            ".sortedWith(compareBy<IndexedValue<ClearList>>({ days(it.value).first() }, { it.index }))",
            ".firstNotNullOfOrNull { EventPlace.effective(it) }",
            "generateSequence(leg) { node -> node.parentListId?.let { list(it) }?.takeIf { it.id != node.id } }",
            "state.stayLegs(TripTree.root(it.stop, state.lists) ?: it.stop)",
            "val pick = TripStay.Pick.opening(mode.stop.id.toString(), legs.map { state.stayLeg(it) })",
            "val match = TripStay.leg(hotel, stayLegs.map { state.stayLeg(it) }, stayChosenId ?: stayLegId)",
            "if (staying != null) followHotel(picked)",
            "if (staying != null) followHotel(null)",
            "if (moved && (range.proposed || range.saved == null || !TripStay.isInside(range, days))) proposeNights(leg)",
            "byHotel = stayPick.byHotel && place != null,",
            "stateDescription = suggestedState",
            "if (moved && (range.proposed || range.saved == null)) {",
            "name.isNotBlank() && stayLeg != null && !stayPick.isSuggestion && TripStay.canAdd(range, stayDays)",
            "if (stay.suggested || stay.legs.size >= 2) {",
            "setStayPick(stayPick.confirmed())",
            "setStayPick(stayPick.choosing(id))",
            "Symbol(if (suggested) \"checkmark.circle\" else \"chevron.up.chevron.down\", if (suggested) 17f else 13f, tint)",
            "suggested = stayPick.isSuggestion && stayLeg != null,",
            "far = stayMatch?.far == true,",
            "staying != null -> state.zone(stayLeg ?: staying.stop)",
            "val leg = form.stayLeg ?: stop.id",
            "actions.addStay(leg, form)",
        )) {
            assertTrue("$snippet isn't in the Kotlin", snippet in kotlin)
        }
    }

    /**
     * F8 (docs/plans/designs/F8-suggestions-you-can-trust.md): a leg's stays' hotels say where it is too (§1); each stop
     * suggestion resolved in the sheet is counted when the stay is added (§3); and a confirmation can be undone for 5 s, a
     * later pick, hotel or nights of the user's dropping the offer (§4), as iOS's sheet does. The reason gives a distance only
     * within the match's 100 km: past it, the leg's name chose it.
     */
    @Test
    fun `a stay's suggestions are counted and a confirmation can be undone as iOS's are`() {
        val rootSwift = swift(root)
        val stopSwift = swift(stop)
        assertTrue("stays: TripStay.stays(plans: plans.map { (name: \$0.name, place: \$0.place) }))" in rootSwift)
        for (snippet in listOf(
            "if let near = stayNearness(from: place, to: stayLeg) {",
            "guard let near = TripStay.near(hotel, to: TripSheet.stayLeg(leg, in: lists)), near.meters <= TripStay.nearMeters else {",
            "resolveStaySuggestion(kept: true)",
            "resolveStaySuggestion(kept: id.uuidString == stayPick.leg)",
            "stayResolutions.append(StayResolution(kind: stayPick.byHotel ? .hotelStop : .nextStop, kept: kept))",
            "do { try await Task.sleep(for: .seconds(Self.undoSeconds)) } catch { return }",
            "guard !Task.isCancelled else { return }",
            "#endif\n        return 5\n    }",
            "RangeCalendar(pick: stayRangeSelection, today: TripTime.localDate(Date(), zone: zone))",
            "range = picked\n            dropStayUndo()",
            "if stayUndo != nil, !stayPick.isSuggestion, let stayLeg {",
            "stayPick = undo.pick",
            "range = undo.range",
            "stayResolutions = undo.resolutions",
            "dropStayUndo()",
            "for resolution in stayResolutions { SuggestionTally.recordOnDevice(resolution.kind, kept: resolution.kept) }",
        )) {
            assertTrue("$snippet isn't in the Swift", snippet in stopSwift)
        }
        for (snippet in listOf(
            "stays = TripStay.stays(plans.map { it.name to it.place }),",
            "stayLeg?.let { TripStay.near(TravelPoint(hotel.latitude, hotel.longitude), state.stayLeg(it)) }",
            "?.takeIf { it.meters <= TripStay.NEAR_METERS }",
            "the old ones back.\n                                    stayUndo = null",
            "resolveStaySuggestion(true)",
            "resolveStaySuggestion(id == stayLegId)",
            "val kind = if (stayPick.byHotel) SuggestionTally.Kind.HOTEL_STOP else SuggestionTally.Kind.NEXT_STOP",
            "private const val STAY_UNDO_SECONDS = 5",
            "confirmed = stayUndo != null && !stayPick.isSuggestion && stayLeg != null,",
            "setStayPick(undo.pick)",
            "stayResolutions = undo.resolutions",
            "onSave(StopForm(name, place, days?.first, days?.second, stayLeg?.id, stayResolutions))",
            "SuggestionTallyStore.record(settings, form.suggestions)",
        )) {
            assertTrue("$snippet isn't in the Kotlin", snippet in kotlin)
        }
        // A plain pick and a new hotel both drop the offer, on each platform.
        assertTrue("} else {\n            dropStayUndo()\n        }" in stopSwift)
        assertTrue("private func followHotel(_ hotel: Place?) {\n        dropStayUndo()" in stopSwift)
        assertTrue(
            "} else {\n            // A later change of the user's is theirs: Undo no longer offers to replace it.\n" +
                "            stayUndo = null" in kotlin,
        )
        assertTrue("val followHotel: (Place?) -> Unit = { hotel ->\n        stayUndo = null" in kotlin)
    }

    /**
     * The More menu's bill and alert items (seams review S1, S2; `moreMenu`, ViewsTripRootView.swift:570-640): Shift Later Plans
     * ending the first section, then Scan Bill and Bills (n), then Activity and Mute/Unmute Alerts, then the owner's Turn Back or
     * Move Out, and Delete Stop last, in that order, with iOS's symbols; the toast lasts 2.5 s.
     */
    @Test
    fun `the bill and alert items are in iOS's order with iOS's symbols`() {
        val ios = swift(root)
        val order =
            listOf(
                "Shift Later Plans",
                "billItems",
                "\"Activity\"",
                "trip-mute",
                "trip-turn-back",
                "trip-move-out",
                "Label(\"Delete Stop\"",
            )
        val iosAt = order.map { ios.indexOf(it, ios.indexOf("private func moreMenu(")) }
        assertTrue("iOS order: $iosAt", iosAt.all { it > 0 } && iosAt == iosAt.sorted())
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText()
        val at =
            listOf(
                "trip-shift-later",
                "list-scan-bill",
                "list-bills",
                "clock.arrow.circlepath",
                "trip-mute",
                "trip-turn-back",
                "trip-move-out",
                "trash",
            ).map { android.indexOf("\"$it\"", android.indexOf("private fun MoreMenu")) }
        assertTrue("Android order: $at", at.all { it > 0 } && at == at.sorted())
        for (symbol in listOf("person.2.crop.square.stack", "list.bullet.rectangle", "bell.slash", "\"bell\"")) {
            assertTrue("$symbol isn't in the Swift", symbol in ios)
            assertTrue("$symbol isn't in the Kotlin", symbol in android)
        }
        assertTrue("try? await Task.sleep(for: .seconds(2.5))" in ios || "2.5" in ios)
        assertTrue("TOAST_MILLIS = 2500L" in android)
        // The banner and the sheets are the list screen's own.
        assertTrue("BillPickBanner(bill: bill" in ios && "billsScope: .trip(node: node, scope: scope)" in ios)
    }

    /**
     * M8 §9.2 (ViewsTripRootView.swift:262-306, :423-460): Add Expense (`trip-add-expense`) follows Scan Bill, Balances
     * (`trip-balances`) follows Bills (n) and is the whole trip's; Balances shows with a bill or a payment and never on an archived
     * trip; the sheets are the trip's own over its root; the alert's route reads the whole tree.
     */
    @Test
    fun `the balances entries are iOS's identifiers symbols order and conditions`() {
        val ios = swift(root)
        for (id in listOf("trip-add-expense", "trip-balances")) assertTrue("$id in iOS", "accessibilityIdentifier(\"$id\")" in ios)
        val iosAt =
            listOf(
                "list-scan-bill",
                "trip-add-expense",
                "list-bills",
                "trip-balances",
            ).map { ios.indexOf("accessibilityIdentifier(\"$it\")") }
        assertTrue("iOS order: $iosAt", iosAt.all { it > 0 } && iosAt == iosAt.sorted())
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText()
        val at =
            listOf("trip-shift-later", "list-scan-bill", "trip-add-expense", "list-bills", "trip-balances")
                .map { android.indexOf("\"$it\"", android.indexOf("private fun MoreMenu")) }
        assertTrue("Android order: $at", at.all { it > 0 } && at == at.sorted())
        assertTrue(
            "let balances = !readOnly && (count > 0 || hasSettlements)" in ios.replace("\n", "").replace("  ", " ") ||
                "!readOnly && (count > 0 || hasSettlements)" in ios,
        )
        assertTrue("node.isSharedRemotely ? SharedBills.shared.balancesAvailable == true : true" in ios)
        assertTrue(".trip(rootID: node.treeRootID)" in ios && "TripTree.tree(rootID: node.treeRootID, in: lists).map(\\.id)" in ios)
        assertTrue("onShowBalances != null && !readOnly && (listed || bills.hasSettlements)" in android)
    }

    /**
     * The ideas board's vote button (M9c §A6; `PlanVoteButton`, ViewsPlanCard.swift): its identifier `plan-vote-<uuid>`, label, value
     * (`VoteText.value`) and thumb symbols, its size, padding, tint and font, and the card menu's entry right after View Details and
     * before the editors-only block, as iOS orders them. The order's call is `IdeaOrder.sorted` through `TripPlanEdits.ideas`.
     */
    @Test
    fun `the vote button is iOS's`() {
        val ios = swift(card)
        for (line in listOf(
            "identifier: \"plan-vote-\\(uuid)\"",
            ".accessibilityLabel(\"Vote\")",
            ".accessibilityValue(VoteText.value(tally))",
            ".accessibilityAddTraits(mine ? [.isButton, .isSelected] : .isButton)",
            "Image(systemName: mine ? \"hand.thumbsup.fill\" : \"hand.thumbsup\")",
            "if tally.count > 0 { Text(\"\\(tally.count)\").monospacedDigit() }",
            ".appFont(size: 15, weight: .semibold)",
            ".foregroundStyle(mine ? accent : theme.textSecondary)",
            ".padding(.horizontal, 10)",
            ".padding(.vertical, 6)",
            ".background(Capsule().fill(mine ? accent.opacity(0.15) : theme.field))",
            ".frame(minWidth: 44, minHeight: 44)",
            "HapticFeedback.impact(.light)",
            "if let vote, isIdea, typeSize.isAccessibilitySize",
        )) {
            assertTrue("`$line` isn't in $card", line in ios)
        }
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/PlanCard.kt").readText()
        for (line in listOf(
            "\"plan-vote-\$uuid\"",
            "stateDescription = value",
            "selected = vote.mine",
            "VoteText.value(VoteTally(vote.count, vote.mine))",
            "\"hand.thumbsup.fill\" else \"hand.thumbsup\"",
            "if (vote.count > 0)",
            "15f, tint",
            "appNumber(15f, tint, FontWeight.SemiBold)",
            "horizontal = 10.dp, vertical = 6.dp",
            "accent.copy(alpha = 0.15f)",
            // iOS's 44 pt target is Android's 48 dp (house style §9).
            "minWidth = MinTouch, minHeight = MinTouch",
            "ClearlistHaptic.LIGHT",
        )) {
            assertTrue("`$line` isn't in PlanCard.kt", line in android)
        }
        // The menu entry: after View Details, before the editors-only entries, in both.
        val iosMenu = ios.indexOf("private var menu")
        val iosAt = listOf("Label(\"View Details\"", "if let vote, isIdea {", "if access.canEdit {").map { ios.indexOf(it, iosMenu) }
        assertTrue("iOS menu order: $iosAt", iosAt.all { it > 0 } && iosAt == iosAt.sorted())
        val androidMenu = android.indexOf("private fun planMenu")
        val androidAt =
            listOf(
                "MenuEntry(viewDetails",
                "if (vote != null)",
                "if (!access.canEdit) return@buildList",
            ).map { android.indexOf(it, androidMenu) }
        assertTrue("Android menu order: $androidAt", androidAt.all { it > 0 } && androidAt == androidAt.sorted())
        // The agenda: the order through the tallies, the header's byVotes, the card's conditions.
        val agendaSwift = swift(agenda)
        for (line in listOf(
            "tallies: showsVotes ? votes.tallies(listID: node.id) : nil",
            "let byVotes = showsVotes && ideas.contains { !\$0.isCrossedOut && votes.tally(itemID: \$0.id, listID: node.id).count > 0 }",
            "vote: idea && showsVotes && !item.isCrossedOut ? vote(for: item) : nil",
            "guard !readOnly, let root = TripTree.root(of: node, in: lists), root.isSharedRemotely, !root.isArchived else { return false }",
            "votes.showsVotes(listID: node.id)",
            "if StopAgendaVotes.opens(node: node, lists: lists, readOnly: readOnly) { votes.open(listIDs: [node.id]) }",
            "!readOnly && TripTree.root(of: node, in: lists)?.isSharedRemotely == true",
            "votes.setVote(!tally.mine, itemID: item.id, listID: listID)",
        )) {
            assertTrue("`$line` isn't in $agenda", line in agendaSwift)
        }
        assertTrue("IdeaOrder.sorted" in swift("ServicesTripPlanEdits.swift"))
        for (words in listOf("No votes", "Your vote", "\\(votes(tally.count)), including yours", "^[\\(n) vote](inflect: true)")) {
            assertTrue("`$words` isn't in UtilitiesPlanVotes.swift", words in swift("UtilitiesPlanVotes.swift"))
        }
        val agendaKotlin = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/StopAgendaScreen.kt").readText()
        for (line in listOf(
            "state.showsVotes(node)",
            "TripPlanEdits.ideas(items, days, tallies)",
            "!it.isCrossedOut && state.votes.tally(node.id, it.id).count > 0",
            "row.idea && showsVotes && !row.item.isCrossedOut",
            "actions.setVote(node.id, row.item.id, !tally.mine)",
            "if (!state.readOnly) actions.votesShown(node.id)",
        )) {
            assertTrue("`$line` isn't in StopAgendaScreen.kt", line in agendaKotlin)
        }
    }

    /** The Trip kind (ViewsComponentsListKinds.swift:38-41): after To-do, general, teal, with its keywords. */
    @Test
    fun `the trip kind is iOS's`() {
        val kinds = swift("ViewsComponentsListKinds.swift")
        assertTrue(
            (
                ".init(id: \"trip\", name: \"Trip\", symbol: \"signpost.right.and.left\", " +
                    "emoji: \"🧭\", type: .general, colorHex: \"#2DD4BF\","
            ) in
                kinds,
        )
        assertTrue("keywords: [\"itinerary\", \"road trip\", \"city break\", \"interrail\", \"tour\"]" in kinds)
        val trip = ListKind.all.first { it.id == "trip" }
        assertEquals(
            listOf("Trip", "signpost.right.and.left", "🧭", ListType.GENERAL, "#2DD4BF"),
            listOf(trip.name, trip.symbol, trip.emoji, trip.type, trip.colorHex),
        )
        assertEquals(listOf("itinerary", "road trip", "city break", "interrail", "tour"), trip.keywords)
        assertEquals("todo", ListKind.all[ListKind.all.indexOf(trip) - 1].id)
    }

    /** The seed's trip: Spring tour, London (3 days) and Paris (2), as ServicesTripSeed.swift lays it out. */
    @Test
    fun `the seed is iOS's trip`() {
        val seed = swift("ServicesTripSeed.swift")
        assertTrue(
            "static let tripName = \"Spring tour\"" in seed && "static let londonDays = 3" in seed && "static let parisDays = 2" in seed,
        )
        assertEquals("Spring tour", TripSeed.TRIP_NAME)
        assertEquals(3, TripSeed.LONDON_DAYS)
        assertEquals(2, TripSeed.PARIS_DAYS)
        assertEquals(3L, TripSeed.FIRST_DAY_OFFSET)
    }
}

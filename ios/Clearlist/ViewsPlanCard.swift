//
//  ViewsPlanCard.swift
//  Clearlist
//
//  A plan as a card (holiday plan M5, docs/plans/designs/M5-trips.md §6.3), shared by the stop agenda and the Day
//  screen: a check button, the time, the name, one secondary line (place, booking, cost) and the link chip.
//  Checks and crosses out like a list row (M2); tapping opens Item Details. On a day, the time is a button and the menu
//  has "Set Time…": both open a time popover (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.1).
//

import SwiftData
import SwiftUI

/// What a plan card's menu, swipes and VoiceOver actions do. The screen supplies them.
struct PlanActions {
    var open: () -> Void
    var toggleCheck: () -> Void
    var toggleCrossOut: () -> Void
    var moveToDay: (String) -> Void
    var moveToIdeas: () -> Void
    var moveToStop: (ClearList) -> Void
    var delete: () -> Void
    /// The stop's days (for "Move to Day") with their "Sun 2 Jun" titles.
    var days: [String]
    /// The other stops of the trip (for "Move to Stop").
    var stops: [ClearList]
    /// "Move Earlier" / "Move Later" within the plan's day; nil at the day's ends and for Ideas.
    var moveEarlier: (() -> Void)?
    var moveLater: (() -> Void)?
    /// F2 §4.1: the plan's start as a minute of its day in the stop's zone; nil clears it (`TripPlanEdits.setTime`).
    /// Nil where the time can't be set here.
    var setTime: ((Int?) -> Void)? = nil
    /// F2 §9.1: today, in the stop's zone, when it's one of `days` (`TripToday.day`), for "Move to Today"; else nil.
    var today: String? = nil
    /// The person may not remove this plan (the item rules, docs/groups/DESIGN.md D27): the move is offered as a copy.
    var movesAsCopy = false
}

/// An Idea card's vote on the ideas board (M9c §A6): the tally and what a tap does.
struct PlanVote {
    var tally: VoteTally
    var toggle: () -> Void
}

struct PlanCard: View {
    let item: ListItem
    let zone: TimeZone
    let accent: Color
    let access: TripAccess
    let actions: PlanActions
    /// Ideas show a remembered time muted.
    var isIdea = false
    /// Set on a shared trip's live Idea cards while votes are shown.
    var vote: PlanVote? = nil
    let tapGate: RowTapGate

    @AppStorage("clearlist.crossOutGesture") private var crossOutGestureRaw = "doubleTap"
    @Environment(\.openURL) private var openURL
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.modelContext) private var modelContext
    @Environment(\.deviceZone) private var deviceZone
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var editingTime = false
    @State private var pickedTime = Date()
    @State private var timeTouched = false
    @State private var clearsTime = false

    private var crossOutGesture: CrossOutGesture { .from(crossOutGestureRaw) }
    private var canCrossOut: Bool { access.canEdit && !item.isChecked }
    private var usesDoubleTap: Bool {
        RowActivation.usesDoubleTap(gesture: crossOutGesture, isChecked: item.isChecked, isViewer: !access.canEdit, isEditing: false)
    }
    private var fade: Double { RowFade.opacity(for: item, highContrast: reduceTransparency || contrast == .increased) }
    private var uuid: String { item.id.uuidString.lowercased() }
    /// A plan on a day that this person may edit (F2 §4.1). Ideas and viewers keep the time as text.
    private var canSetTime: Bool { access.canEdit && !isIdea && item.dayDate != nil && actions.setTime != nil }

    var body: some View {
        let theme = Theme.current
        HStack(alignment: .top, spacing: 10) {
            CheckboxButton(itemName: item.name, isChecked: item.isChecked, color: accent) {
                guard access.canEdit else { return }
                actions.toggleCheck()
            }
            .frame(minWidth: 44, minHeight: 44)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(item.isChecked ? "Done" : "Not done")
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("plan-check-\(uuid)")

            if let vote, isIdea, typeSize.isAccessibilitySize {
                // At accessibility sizes the button goes under the text so the name keeps its width.
                VStack(alignment: .leading, spacing: 0) {
                    detailsButton(theme)
                    PlanVoteButton(tally: vote.tally, accent: accent, toggle: vote.toggle, identifier: "plan-vote-\(uuid)")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                detailsButton(theme)
                if let vote, isIdea {
                    PlanVoteButton(tally: vote.tally, accent: accent, toggle: vote.toggle, identifier: "plan-vote-\(uuid)")
                }
            }
        }
        .padding(.vertical, 6)
        .padding(.leading, 6)
        .padding(.trailing, 12)
        .background(theme.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .contextMenu { menu }
        .popover(isPresented: $editingTime) { timePopover }
        .onChange(of: editingTime) { _, showing in if !showing { commitTime() } }
    }

    // MARK: Time (F2 §4.1)

    private var timePopover: some View {
        VStack(spacing: 12) {
            DatePicker("Time", selection: $pickedTime, displayedComponents: .hourAndMinute)
                #if canImport(UIKit)
                .datePickerStyle(.wheel)
                #endif
                .labelsHidden()
                .environment(\.timeZone, zone)
                .onChange(of: pickedTime) { _, _ in timeTouched = true }
                .accessibilityIdentifier("plan-time-picker")
            HStack(spacing: 24) {
                if item.startAt != nil {
                    Button("No Time") {
                        clearsTime = true
                        editingTime = false
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("plan-time-none")
                }
                // The time shown, as it is: an untimed plan takes the 09:00 it opens on without a turn of the wheel.
                Button("Done") {
                    timeTouched = true
                    editingTime = false
                }
                .fontWeight(.semibold)
                .frame(minHeight: 44)
                .accessibilityIdentifier("plan-time-done")
            }
        }
        .padding()
        .presentationCompactAdaptation(.popover)
        .frame(minWidth: 240)
    }

    /// The popover starts at the plan's time, else 09:00 on its day (as Item Details' Time switch does).
    private func beginTimeEdit() {
        pickedTime = item.startAt ?? item.dayDate.flatMap { TripTime.instant(day: $0, minute: 540, zone: zone) } ?? Date()
        timeTouched = false
        clearsTime = false
        editingTime = true
    }

    /// Applied once, as the popover closes: not on every turn of the wheel, so the day re-flows once. Closing it by
    /// tapping outside applies a turned wheel; Done applies the time shown.
    private func commitTime() {
        defer { timeTouched = false; clearsTime = false }
        guard let setTime = actions.setTime else { return }
        if clearsTime {
            setTime(nil)
        } else if timeTouched {
            let minute = TripTime.minuteOfDay(pickedTime, zone: zone)
            if item.startAt.map({ TripTime.minuteOfDay($0, zone: zone) }) != minute { setTime(minute) }
        }
    }

    private func detailsButton(_ theme: Theme) -> some View {
        detailsCard(theme)
            .overlay(alignment: .topLeading) { timeButton(theme) }
    }

    private var setTimeAction: (() -> Void)? {
        if canSetTime { return { beginTimeEdit() } }
        return nil
    }

    private func detailsCard(_ theme: Theme) -> some View {
        Button {
            if usesDoubleTap {
                tapGate.tap(item.id, single: {
                    if ListViewSafety.isAvailable(item, in: modelContext) { actions.open() }
                }, double: { actions.toggleCrossOut() })
            } else {
                actions.open()
            }
        } label: {
            content(theme)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityHint(item.startAt.flatMap { TripText.yourTime($0, stopZone: zone, deviceZone: deviceZone) } ?? "")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("plan-\(uuid)")
        .modifier(PlanAccessibilityActions(item: item, canEdit: access.canEdit, canCrossOut: canCrossOut,
                                           opensDirectly: usesDoubleTap, actions: actions,
                                           setTime: setTimeAction))
    }

    private func timeText(_ time: String, _ theme: Theme) -> some View {
        Text(time)
            .appFont(size: 13, weight: .semibold)
            .monospacedDigit()
            .foregroundStyle(item.isChecked ? theme.textTertiary : accent)
    }

    /// F2 §4.1: the time as a button, over the place `content` keeps for it. An overlay after the card's accessibility
    /// element, so VoiceOver and UI tests reach it (`plan-time-<uuid>`); inside the card's button it would be one of the
    /// children the card ignores. Its taps come from its own frame grown over the card's top padding, never over the name.
    @ViewBuilder
    private func timeButton(_ theme: Theme) -> some View {
        if canSetTime, let start = item.startAt,
           let time = TripText.planTime(start: start, end: item.endAt, durationMinutes: item.durationMinutes, zone: zone) {
            Button(action: beginTimeEdit) {
                timeText(time, theme)
                    .padding(.top, 12)
                    .padding(.bottom, 2)
                    .padding(.trailing, 20)
                    .contentShape(Rectangle())
                    .padding(.top, -12)
                    .padding(.bottom, -2)
                    .padding(.trailing, -20)
            }
            .buttonStyle(.plain)
            .opacity(fade)
            .accessibilityLabel("Change time, \(TripText.time(start, zone: zone))")
            .accessibilityIdentifier("plan-time-\(uuid)")
            // `content`'s top padding: the text lands exactly on the place kept for it.
            .padding(.top, 6)
        }
    }

    private func content(_ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            if let time = TripText.planTime(start: item.startAt, end: item.endAt, durationMinutes: item.durationMinutes,
                                            zone: zone) {
                if canSetTime, item.startAt != nil {
                    // Drawn by `timeButton` over the card, outside its accessibility element: here it only keeps its place.
                    timeText(time, theme).hidden()
                } else {
                    Text(time)
                        .appFont(size: 13, weight: .semibold)
                        .monospacedDigit()
                        .foregroundStyle(isIdea || item.isChecked ? theme.textTertiary : theme.textSecondary)
                        .opacity(fade)
                }
            }
            Text(item.name)
                .appFont(size: 17)
                .foregroundStyle(item.isChecked ? theme.textSecondary : theme.text)
                .strikethrough(item.isChecked || item.isCrossedOut, color: item.isCrossedOut ? theme.text : theme.textSecondary)
                .lineLimit(2)
                .opacity(fade)
            if let details = TripText.planDetails(placeName: item.placeName, bookingRef: item.bookingRef,
                                                  costMinor: item.costMinor, currency: item.currency) {
                Text(details)
                    .appFont(size: 13)
                    .foregroundStyle(theme.textSecondary)
                    .lineLimit(2)
                    .opacity(fade)
            }
            if let link = item.link, let url = LinkURL.openURL(link), let host = LinkURL.displayHost(link) {
                LinkChip(link: link, host: host, itemName: item.name, isChecked: item.isChecked) { openURL(url) }
                    .opacity(fade)
            }
        }
        .padding(.vertical, 6)
    }

    private var label: String {
        TripText.planLabel(name: item.name, start: item.startAt, end: item.endAt, durationMinutes: item.durationMinutes,
                           zone: zone, placeName: item.placeName, bookingRef: item.bookingRef, costMinor: item.costMinor,
                           currency: item.currency, isChecked: item.isChecked, isCrossedOut: item.isCrossedOut)
    }

    @ViewBuilder
    private var menu: some View {
        Button { actions.open() } label: { Label("View Details", systemImage: "info.circle") }
        if let vote, isIdea {
            // Viewers vote too, so this sits outside the canEdit block.
            Button { vote.toggle() } label: {
                Label(vote.tally.mine ? "Remove Vote" : "Vote", systemImage: vote.tally.mine ? "hand.thumbsup.fill" : "hand.thumbsup")
            }
        }
        if access.canEdit {
            if canCrossOut {
                Button { actions.toggleCrossOut() } label: {
                    Label(item.isCrossedOut ? "Restore" : "Cross Out",
                          systemImage: item.isCrossedOut ? "arrow.uturn.backward" : "strikethrough")
                }
            }
            if canSetTime {
                Button(action: beginTimeEdit) { Label("Set Time…", systemImage: "clock") }
            }
            if let earlier = actions.moveEarlier { Button(action: earlier) { Label("Move Earlier", systemImage: "arrow.up") } }
            if let later = actions.moveLater { Button(action: later) { Label("Move Later", systemImage: "arrow.down") } }
            PlanMoveMenus(actions: actions, currentDay: item.dayDate)
            Divider()
            Button(role: .destructive) { actions.delete() } label: { Label("Delete", systemImage: "trash") }
        }
    }
}

/// The thumbs-up on an Idea card (M9c §A6): the count beside it once anyone has voted. One accessibility element: label
/// "Vote", value `VoteText.value`, selected when it is this person's vote.
struct PlanVoteButton: View {
    let tally: VoteTally
    let accent: Color
    let toggle: () -> Void
    let identifier: String

    var body: some View {
        let theme = Theme.current
        let mine = tally.mine
        Button {
            #if canImport(UIKit)
            HapticFeedback.impact(.light)
            #endif
            toggle()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: mine ? "hand.thumbsup.fill" : "hand.thumbsup")
                if tally.count > 0 { Text("\(tally.count)").monospacedDigit() }
            }
            .appFont(size: 15, weight: .semibold)
            .foregroundStyle(mine ? accent : theme.textSecondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(Capsule().fill(mine ? accent.opacity(0.15) : theme.field))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Vote")
        .accessibilityValue(VoteText.value(tally))
        .accessibilityAddTraits(mine ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier(identifier)
    }
}

/// "Move to Today", "Move to Day", "Move to Ideas" and "Move to Stop": the menu and VoiceOver equivalents of dragging.
/// Move to Day and Move to Stop are submenus, so they have no "…".
/// "Move to Today" (F2 §9.1) shows during the stop, for a plan that isn't on today: two taps where the day menu takes three.
struct PlanMoveMenus: View {
    let actions: PlanActions
    let currentDay: String?

    var body: some View {
        if let today = actions.today, today != currentDay {
            Button { actions.moveToDay(today) } label: { Label("Move to Today", systemImage: "sun.max") }
        }
        if !actions.days.isEmpty {
            Menu {
                ForEach(actions.days, id: \.self) { day in
                    Button(TripText.headerDate(day)) { actions.moveToDay(day) }
                        .disabled(day == currentDay)
                }
            } label: { Label("Move to Day", systemImage: "calendar") }
        }
        if currentDay != nil {
            Button { actions.moveToIdeas() } label: { Label("Move to Ideas", systemImage: "lightbulb") }
        }
        if !actions.stops.isEmpty {
            Menu {
                ForEach(actions.stops, id: \.id) { stop in
                    Button(stop.name) { actions.moveToStop(stop) }
                }
            } label: { Label(ItemMove.stopTitle(asCopy: actions.movesAsCopy), systemImage: "arrow.right.circle") }
        }
    }
}

private struct PlanAccessibilityActions: ViewModifier {
    let item: ListItem
    let canEdit: Bool
    let canCrossOut: Bool
    let opensDirectly: Bool
    let actions: PlanActions
    /// Opens the time popover (F2 §4.1); nil where the time can't be set.
    var setTime: (() -> Void)? = nil

    func body(content: Content) -> some View {
        content
            .accessibilityActions {
                if canEdit {
                    Button(item.isChecked ? "Not done" : "Done") { actions.toggleCheck() }
                    if canCrossOut { Button(item.isCrossedOut ? "Restore" : "Cross Out") { actions.toggleCrossOut() } }
                    if let setTime { Button("Set Time…", action: setTime) }
                    if let earlier = actions.moveEarlier { Button("Move Earlier", action: earlier) }
                    if let later = actions.moveLater { Button("Move Later", action: later) }
                    ForEach(actions.days.filter { $0 != item.dayDate }, id: \.self) { day in
                        Button("Move to \(TripText.headerDate(day))") { actions.moveToDay(day) }
                    }
                    if item.dayDate != nil { Button("Move to Ideas") { actions.moveToIdeas() } }
                    ForEach(actions.stops, id: \.id) { stop in
                        Button("\(ItemMove.verb(asCopy: actions.movesAsCopy)) to \(stop.name)") { actions.moveToStop(stop) }
                    }
                    Button("Delete") { actions.delete() }
                }
            }
            .modifier(PlanOpensDirectly(opensDirectly: opensDirectly, open: actions.open))
    }
}

private struct PlanOpensDirectly: ViewModifier {
    let opensDirectly: Bool
    let open: () -> Void

    @ViewBuilder func body(content: Content) -> some View {
        if opensDirectly { content.accessibilityAction(.default) { open() } } else { content }
    }
}

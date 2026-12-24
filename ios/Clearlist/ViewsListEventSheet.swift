//
//  ViewsListEventSheet.swift
//  Clearlist
//
//  Event details on a list (a party's date and place) and, on a shared list,
//  who's coming. The card sits at the top of the list; tapping it opens the sheet.
//

import SwiftUI
import SwiftData

/// "Going", "Maybe" or "Can't", as `list_rsvps` stores them.
enum RSVPStatus: String, CaseIterable, Identifiable {
    case going, maybe
    case notGoing = "not_going"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .going: return "Going"
        case .maybe: return "Maybe"
        case .notGoing: return "Can't Go"
        }
    }

    var symbol: String {
        switch self {
        case .going: return "checkmark.circle.fill"
        case .maybe: return "questionmark.circle.fill"
        case .notGoing: return "xmark.circle.fill"
        }
    }

    var color: Color {
        switch self {
        case .going: return .green
        case .maybe: return .orange
        case .notGoing: return .secondary
        }
    }

    /// The reply's words beside its coloured symbol: green and orange words were 2.2:1 on white.
    var textColor: Color {
        self == .maybe ? .warningText : Theme.current.textSecondary
    }

    /// "4 going · 1 maybe", or nil before anyone replies.
    static func summary(_ replies: [String: String]) -> String? {
        let going = replies.values.filter { $0 == RSVPStatus.going.rawValue }.count
        let maybe = replies.values.filter { $0 == RSVPStatus.maybe.rawValue }.count
        let parts = [going > 0 ? "\(going) going" : nil, maybe > 0 ? "\(maybe) maybe" : nil].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

enum EventText {
    /// "Sat 25 Oct, 19:00", in the reader's locale.
    static func when(_ date: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: timeZone)
        return date.formatted(style.weekday(.abbreviated).day().month(.abbreviated).hour().minute())
    }

    /// The event's dates: `when(start)` alone without an end; `when(start)` + "–23:00" when it ends
    /// the same local day; `when(start)` + " – Mon 23 Nov" when it ends on a later one. Pass
    /// `ClearList.effectiveEventEnd`.
    static func range(_ start: Date, _ end: Date?, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        let from = when(start, locale: locale, timeZone: timeZone)
        guard let end else { return from }
        let calendar = EventRange.gregorian(timeZone)
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: timeZone)
        if calendar.isDate(start, inSameDayAs: end) {
            return from + "–" + end.formatted(style.hour().minute())
        }
        return from + " – " + end.formatted(style.weekday(.abbreviated).day().month(.abbreviated))
    }

    /// A live countdown string: "2d 14h 05m" when a day or more out, "14:05:32"
    /// within the final day ("14h 05m" without seconds), nil once the moment has passed.
    static func liveCountdown(to date: Date, now: Date = .now, showsSeconds: Bool = true) -> String? {
        let remaining = Int(date.timeIntervalSince(now).rounded(.down))
        guard remaining > 0 else { return nil }
        let days = remaining / 86_400
        let hours = (remaining % 86_400) / 3_600
        let minutes = (remaining % 3_600) / 60
        let seconds = remaining % 60
        if days >= 1 { return String(format: "%dd %dh %02dm", days, hours, minutes) }
        if !showsSeconds { return String(format: "%dh %02dm", hours, minutes) }
        return String(format: "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /// What VoiceOver reads for `liveCountdown`, units spelled out: "5 hours, 12 minutes, 3 seconds".
    static func spokenCountdown(to date: Date, now: Date = .now, showsSeconds: Bool = true) -> String? {
        FlipClockFace(to: date, now: now, showsSeconds: showsSeconds)?.spokenText
    }
}

/// The end picker's bounds, and the Open in Maps link.
enum EventRangeInput {
    /// The end can't be before the start or more than 366 days after it (`ServerBounds.maxEventSpanSeconds`).
    static func endRange(start: Date) -> ClosedRange<Date> {
        start...start.addingTimeInterval(TimeInterval(ServerBounds.maxEventSpanSeconds))
    }

    /// `end` kept inside `endRange(start:)`.
    static func clampedEnd(_ end: Date, start: Date) -> Date {
        let range = endRange(start: start)
        return min(max(end, range.lowerBound), range.upperBound)
    }
}

enum EventPlaceLink {
    /// Apple Maps at the place: `https://maps.apple.com/?ll=<lat>,<lng>&q=<name, percent-encoded>`.
    static func url(for place: Place) -> URL? {
        let name = place.name.addingPercentEncoding(withAllowedCharacters: queryAllowed) ?? ""
        return URL(string: "https://maps.apple.com/?ll=\(place.latitude),\(place.longitude)&q=\(name)")
    }

    /// Apple Maps searching for text typed by hand; nil when it's blank.
    static func url(forText text: String) -> URL? {
        guard !text.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        return URL(string: "https://maps.apple.com/?q=\(text.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")")
    }

    /// A name's `&`, `+`, `=` and `#` would otherwise end or split the query.
    private static let queryAllowed: CharacterSet = {
        var set = CharacterSet.urlQueryAllowed
        set.remove(charactersIn: "&+=#?")
        return set
    }()
}

// MARK: - Countdown Pill

/// Updates on the boundaries where `EventText.liveCountdown` changes: each whole
/// minute before `date` until the final day, each second within it (each minute
/// while the system asks for low-frequency updates), then at `date` and once more
/// when the celebration ends. Anchored to `date`, so it's the same schedule
/// whenever the parent redraws.
nonisolated struct CountdownSchedule: TimelineSchedule {
    let date: Date

    func entries(from startDate: Date, mode: Mode) -> AnyIterator<Date> {
        let end = date.addingTimeInterval(EventPhase.celebrationWindow)
        var next: Date? = startDate
        return AnyIterator {
            guard let current = next, current <= end else { return nil }
            let remaining = date.timeIntervalSince(current)
            if remaining <= 0 {
                next = current < end ? end : nil
            } else {
                let step: TimeInterval = remaining > 86_400 || mode == .lowFrequency ? 60 : 1
                // The boundary just after `current`; the nudge keeps float error from repeating it.
                let stepsLeft = max(0, (remaining / step - 1e-6).rounded(.up) - 1)
                next = date.addingTimeInterval(-step * stepsLeft)
            }
            return current
        }
    }
}

/// A fun, live-ticking countdown to a list's event (the flight out, the party).
/// `TimelineView` drives the tick, so there's no retained timer and it pauses
/// automatically when off-screen. Hitting zero on screen buzzes and bursts
/// confetti; "It's time!" then shows for `EventPhase.celebrationWindow`.
struct CountdownPill: View {
    let date: Date
    let accentColor: Color

    @Environment(\.isLuminanceReduced) private var luminanceReduced
    @State private var showConfetti = false

    var body: some View {
        TimelineView(CountdownSchedule(date: date)) { context in
            let phase = EventPhase(date: date, now: context.date)
            // Seconds except on the always-on display.
            let showsSeconds = !luminanceReduced
            let text = EventText.liveCountdown(to: date, now: context.date, showsSeconds: showsSeconds)
            if phase != .over {
                HStack(spacing: 5) {
                    Image(systemName: text == nil ? "party.popper.fill" : "timer")
                        .font(.app(size: 12, weight: .semibold))
                    Text(text ?? "It's time!")
                        .font(.appNumber(size: 14, weight: .semibold))
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .animation(.snappy(duration: 0.2), value: text)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(EventText.spokenCountdown(to: date, now: context.date, showsSeconds: showsSeconds)
                    .map { "Countdown: \($0)" } ?? "Event time reached")
                .foregroundStyle(accentColor)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .glassPill(accent: accentColor, selected: true)
                .overlay {
                    if showConfetti { ConfettiView(color: accentColor) }
                }
                .onChange(of: phase) { old, new in
                    if old == .upcoming && new == .celebrating { celebrate() }
                }
            }
        }
    }

    private func celebrate() {
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        showConfetti = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
            showConfetti = false
        }
    }
}

// MARK: - Card

struct ListEventCard: View {
    let list: ClearList
    let replies: [String: String]
    let accentColor: Color
    let onOpen: () -> Void

    var body: some View {
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 8) {
                if let date = list.eventDate {
                    // Live countdown to the big moment — just for fun.
                    if EventPhase(date: date) != .over {
                        FlipClockView(date: date, accentHex: list.accentColorHex)
                    }
                    HStack(spacing: 6) {
                        Image(systemName: "calendar")
                        Text(EventText.range(date, list.effectiveEventEnd)).fontWeight(.semibold)
                    }
                }
                if let place = list.eventPlace, !place.isEmpty {
                    HStack(spacing: 6) {
                        Image(systemName: "mappin.and.ellipse")
                        Text(place).lineLimit(2)
                    }
                }
                if list.isSharedRemotely, let summary = RSVPStatus.summary(replies) {
                    HStack(spacing: 6) {
                        Image(systemName: "person.2.fill")
                        Text(summary)
                    }
                    .foregroundStyle(.secondary)
                }
            }
            .font(.app(.subheadline))
            .foregroundStyle(.primary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(accentColor.opacity(0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .accessibilityHint("Shows the event details")
        .accessibilityIdentifier("event-card")
    }
}

// MARK: - Sheet

struct ListEventSheet: View {
    @Bindable var list: ClearList
    /// Everyone on a shared list, for "who's coming".
    let people: [AssignablePerson]
    @Binding var replies: [String: String]

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.openURL) private var openURL
    @State private var hasDate = false
    @State private var date = Date()
    @State private var place = ""
    @State private var hasEnd = false
    @State private var endDate = Date()
    /// The structured place; the text field is for a place typed by hand, which stays readable as it was.
    @State private var pickedPlace: Place?
    @State private var path: [PlacePage] = []
    @State private var loadedFields = false
    @State private var replyFailed = false

    private var canEdit: Bool { !list.isSharedViewer }
    private var myReply: RSVPStatus? {
        people.first(where: \.isMe)?.userID.flatMap { replies[$0] }.flatMap(RSVPStatus.init(rawValue:))
    }

    var body: some View {
        NavigationStack(path: $path) {
            Form {
                Group {
                    Section("When") {
                        Toggle("Date & Time", isOn: $hasDate)
                        if hasDate {
                            DatePicker("Starts", selection: $date)
                            Toggle("End Date", isOn: $hasEnd)
                                .accessibilityIdentifier("event-end-toggle")
                            if hasEnd {
                                DatePicker("Ends", selection: $endDate, in: EventRangeInput.endRange(start: date))
                                    .accessibilityIdentifier("event-ends")
                            }
                        }
                    }
                    .disabled(!canEdit)
                    .onChange(of: date) { _, start in
                        endDate = EventRangeInput.clampedEnd(endDate, start: start)
                    }
                    .onChange(of: hasEnd) { _, on in
                        if on && endDate <= date {
                            endDate = EventRange.defaultEnd(start: date, tripLike: EventRange.isTripLike(list))
                        }
                    }

                    whereSection

                    if list.isSharedRemotely {
                        whosComing
                    }
    
                    if canEdit && (list.eventDate != nil || list.eventPlace != nil || list.place != nil) {
                        Section {
                            Button("Remove Event Details", role: .destructive) {
                                hasDate = false
                                hasEnd = false
                                pickedPlace = nil
                                place = ""
                                save()
                                dismiss()
                            }
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Event")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") {
                        save()
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
            .navigationDestination(for: PlacePage.self) { page in
                PlaceSearchView(initialQuery: page.query) { picked in
                    pickedPlace = picked
                    place = picked.name
                    path = []
                }
            }
            .onAppear {
                // Coming back from Find a Place appears again: keep what was picked.
                guard !loadedFields else { return }
                loadedFields = true
                hasDate = list.eventDate != nil
                date = list.eventDate ?? Self.defaultStart()
                place = list.eventPlace ?? ""
                hasEnd = list.effectiveEventEnd != nil
                endDate = list.effectiveEventEnd ?? EventRange.defaultEnd(start: date, tripLike: EventRange.isTripLike(list))
                pickedPlace = list.effectivePlace
            }
            .task { await loadReplies() }
        }
        .presentationDetents([.medium, .large])
    }

    /// A place picked on the map shows as a row (name, address) with Open in Maps and Remove Place; a
    /// place typed by hand keeps its text field, with Find on Map to upgrade it.
    private var whereSection: some View {
        Section("Where") {
            if let picked = pickedPlace {
                Button { path = [PlacePage(query: picked.name)] } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "mappin.and.ellipse")
                            .foregroundStyle(.secondary)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(picked.name)
                                .font(.app(.body))
                                .foregroundStyle(.primary)
                            if let address = picked.address, !address.isEmpty {
                                Text(address)
                                    .font(.app(.footnote))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .disabled(!canEdit)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel([picked.name, picked.address].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", "))
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Changes the place")
                .accessibilityIdentifier("event-place")
                if let maps = EventPlaceLink.url(for: picked) {
                    Button { openURL(maps) } label: {
                        Label("Open in Maps", systemImage: "map")
                    }
                }
                if canEdit {
                    Button("Remove Place", role: .destructive) {
                        pickedPlace = nil
                        place = ""
                    }
                    .accessibilityIdentifier("event-place-remove")
                }
            } else {
                TextField("Place or address", text: $place)
                    .disabled(!canEdit)
                    .accessibilityIdentifier("event-place-field")
                if canEdit {
                    Button { path = [PlacePage(query: place)] } label: {
                        Label("Find on Map", systemImage: "magnifyingglass")
                    }
                    .accessibilityIdentifier("event-place-search")
                }
                if let maps = EventPlaceLink.url(forText: place) {
                    Button { openURL(maps) } label: {
                        Label("Open in Maps", systemImage: "map")
                    }
                }
            }
        }
    }

    private var whosComing: some View {
        Section {
            Picker("Your Reply", selection: Binding(get: { myReply }, set: { reply($0) })) {
                Text("No Reply").tag(RSVPStatus?.none)
                ForEach(RSVPStatus.allCases) { status in
                    Text(status.label).tag(Optional(status))
                }
            }
            ForEach(people.filter { $0.userID != nil }) { person in
                let status = person.userID.flatMap { replies[$0] }.flatMap(RSVPStatus.init(rawValue:))
                HStack(spacing: 10) {
                    PersonAvatar(person: person, size: 26)
                    Text(person.displayName)
                    Spacer()
                    if let status {
                        Label {
                            Text(status.label).foregroundStyle(status.textColor)
                        } icon: {
                            Image(systemName: status.symbol).foregroundStyle(status.color)
                        }
                    } else {
                        Text("No Reply").foregroundStyle(Theme.current.textSecondary)
                    }
                }
                .font(.app(.subheadline))
            }
        } header: {
            Text("Who's Coming")
        } footer: {
            if replyFailed { Text("Couldn't save your reply. Check your connection.").foregroundStyle(Color.warningText) }
        }
    }

    /// 7 pm today, or tomorrow once that's passed.
    static func defaultStart(now: Date = .now, calendar: Calendar = .current) -> Date {
        let today = calendar.date(bySettingHour: 19, minute: 0, second: 0, of: now) ?? now
        return today > now ? today : calendar.date(byAdding: .day, value: 1, to: today) ?? today
    }

    private func save() {
        guard canEdit, ListViewSafety.isAvailable(list, in: modelContext) else { return }
        let trimmed = place.trimmingCharacters(in: .whitespacesAndNewlines)
        let newDate = hasDate ? date : nil
        let newEnd = newDate.flatMap { start in hasEnd ? max(endDate, start) : nil }
        let newPlace = ServerBounds.place(pickedPlace)
        let newText = newPlace?.name ?? (trimmed.isEmpty ? nil : ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength))
        guard newDate != list.eventDate || newEnd != list.eventEndDate || newText != list.eventPlace
                || newPlace != list.place else { return }
        list.eventDate = newDate
        list.eventEndDate = newEnd
        list.eventPlace = newText
        list.place = newPlace
        list.markAsUpdated()
    }

    private func reply(_ status: RSVPStatus?) {
        guard let me = people.first(where: \.isMe)?.userID else { return }
        let previous = replies[me]
        replies[me] = status?.rawValue
        let listID = list.id
        Task {
            do {
                try await SupabaseManager.shared.setRSVP(listID: listID, status: status?.rawValue)
                replyFailed = false
            } catch {
                replies[me] = previous
                replyFailed = true
            }
        }
    }

    private func loadReplies() async {
        guard list.isSharedRemotely, let loaded = try? await SupabaseManager.shared.fetchRSVPs(listID: list.id) else { return }
        replies = loaded
    }
}

#Preview("Event Card + Countdown") {
    let trip = ClearList(name: "Barcelona Work Trip", emoji: "🧳", listType: .packing, accentColorHex: "#5856D6")
    trip.eventDate = Date().addingTimeInterval(3 * 86_400 + 2 * 3_600 + 30 * 60)
    trip.eventPlace = "BCN Airport, Terminal 1"
    let party = ClearList(name: "Birthday Party", emoji: "🎉", listType: .general, accentColorHex: "#FF2D55")
    party.eventDate = Date().addingTimeInterval(5 * 3_600 + 12 * 60 + 8)
    return VStack(spacing: 16) {
        ListEventCard(list: trip, replies: [:], accentColor: Color(hex: trip.accentColorHex)) {}
        ListEventCard(list: party, replies: [:], accentColor: Color(hex: party.accentColorHex)) {}
    }
    .padding(.vertical)
    .background(Color.secondarySystemBackground)
}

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

    /// "Today", "Tomorrow", "In 6 days", "Started"; nil more than a fortnight out.
    static func countdown(to date: Date, now: Date = .now, calendar: Calendar = .current) -> String? {
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: now),
                                           to: calendar.startOfDay(for: date)).day ?? 0
        switch days {
        case ..<0: return nil
        case 0: return date < now ? "Started" : "Today"
        case 1: return "Tomorrow"
        case 2...14: return "In \(days) days"
        default: return nil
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
            VStack(alignment: .leading, spacing: 6) {
                if let date = list.eventDate {
                    HStack(spacing: 6) {
                        Image(systemName: "calendar")
                        Text(EventText.when(date)).fontWeight(.semibold)
                        if let countdown = EventText.countdown(to: date) {
                            Text("· \(countdown)").foregroundStyle(.secondary)
                        }
                    }
                }
                if let place = list.eventPlace, !place.isEmpty {
                    HStack(spacing: 6) {
                        Image(systemName: "mappin.and.ellipse")
                        Text(place).lineLimit(1)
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
    @State private var replyFailed = false

    private var canEdit: Bool { !list.isSharedViewer }
    private var myReply: RSVPStatus? {
        people.first(where: \.isMe)?.userID.flatMap { replies[$0] }.flatMap(RSVPStatus.init(rawValue:))
    }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section("When") {
                        Toggle("Date & Time", isOn: $hasDate)
                        if hasDate {
                            DatePicker("Starts", selection: $date)
                        }
                    }
                    .disabled(!canEdit)
    
                    Section("Where") {
                        TextField("Place or address", text: $place)
                            .disabled(!canEdit)
                        if !place.trimmingCharacters(in: .whitespaces).isEmpty,
                           let maps = URL(string: "https://maps.apple.com/?q=\(place.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")") {
                            Button { openURL(maps) } label: {
                                Label("Open in Maps", systemImage: "map")
                            }
                        }
                    }
    
                    if list.isSharedRemotely {
                        whosComing
                    }
    
                    if canEdit && (list.eventDate != nil || list.eventPlace != nil) {
                        Section {
                            Button("Remove Event Details", role: .destructive) {
                                hasDate = false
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
                    Button("Done") {
                        save()
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
            .onAppear {
                hasDate = list.eventDate != nil
                date = list.eventDate ?? Self.defaultStart()
                place = list.eventPlace ?? ""
            }
            .task { await loadReplies() }
        }
        .presentationDetents([.medium, .large])
    }

    private var whosComing: some View {
        Section {
            Picker("Your reply", selection: Binding(get: { myReply }, set: { reply($0) })) {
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
                        Label(status.label, systemImage: status.symbol)
                            .foregroundStyle(status.color)
                    } else {
                        Text("No reply").foregroundStyle(.tertiary)
                    }
                }
                .font(.app(.subheadline))
            }
        } header: {
            Text("Who's Coming")
        } footer: {
            if replyFailed { Text("Couldn't save your reply. Check your connection.").foregroundStyle(.red) }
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
        let newPlace = trimmed.isEmpty ? nil : ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength)
        guard newDate != list.eventDate || newPlace != list.eventPlace else { return }
        list.eventDate = newDate
        list.eventPlace = newPlace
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

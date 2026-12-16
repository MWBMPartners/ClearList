import SwiftData
import SwiftUI

/// Shared presentation; ordinary itinerary models remain untouched while proposals are reviewed.
struct TripAIButton: View {
    let root: ClearList
    let lists: [ClearList]
    var selectedNode: UUID?
    var selectedDay: String?
    @ObservedObject private var ai = TripAI.shared
    @Environment(\.modelContext) private var context
    @Environment(\.scenePhase) private var scene
    @State private var presented = false

    var body: some View {
        Group {
            if ai.state(root.id)?.canManage == true {
                Button { presented = true } label: { BarIcon("Suggest itinerary", systemImage: "sparkles") }
                    .accessibilityLabel("Suggest itinerary")
                    .accessibilityIdentifier("trip-ai-generate")
            }
        }
        .alert("Couldn’t update itinerary", isPresented: Binding(get: { ai.error(root.id) != nil }, set: { if !$0 { ai.clearError(root.id) } })) { Button("OK") { ai.clearError(root.id) } } message: { Text(ai.error(root.id) ?? "") }
        .sheet(isPresented: $presented) { TripAISheet(root: root, lists: lists, selectedNode: selectedNode, selectedDay: selectedDay) }
        .task(id: scene) {
            guard scene == .active else { return }
            repeat {
                await ai.refresh(root: root, lists: lists, context: context)
                do { try await Task.sleep(for: .seconds(20)) } catch { return }
            } while !Task.isCancelled
        }
    }
}

struct TripAISheet: View {
    let root: ClearList
    let lists: [ClearList]
    var selectedNode: UUID?
    var selectedDay: String?
    @ObservedObject private var ai = TripAI.shared
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    @State private var scope = "trip"
    @State private var selectedDays: Set<String> = []
    @State private var replaceDrafts = false
    @State private var interests: Set<String> = ["culture", "food"]
    @State private var transport: Set<String> = ["walk"]
    @State private var avoid: Set<String> = []
    @State private var pace = "balanced"
    @State private var budget = "medium"
    @State private var start = 9
    @State private var end = 20
    @State private var walking = 60
    @State private var ready = false
    private var state: TripAIState? { ai.state(root.id) }
    private var busy: Bool { ai.isBusy(root.id) }
    private var tree: [ClearList] { TripTree.tree(rootID: root.id, in: lists) }
    private var days: [String] { TripTree.tripDays(rootID: root.id, in: lists) }
    private var scopeBody: [String: Any] {
        ["listIds": (scope == "trip" ? tree.map(\.id) : [selectedNode ?? root.id]).map { $0.uuidString.lowercased() },
         "days": scope == "day" ? [selectedDay ?? days.first ?? ""] : (scope == "selected" ? selectedDays.sorted() : days)]
    }

    var body: some View {
        NavigationStack {
            Form {
                if state?.canManage != true {
                    Text("Only trip admins can generate itineraries.")
                } else {
                    Section("Plan") {
                        Picker("Scope", selection: $scope) {
                            Text("Whole trip").tag("trip")
                            Text("Selected days").tag("selected")
                            if selectedNode != nil { Text("This stop").tag("stop") }
                            if selectedDay != nil { Text("This day").tag("day") }
                        }.disabled(ready || busy)
                        if scope == "selected" { ForEach(days, id: \.self) { choice($0, id: $0, values: $selectedDays) } }
                        if state?.suggestions.contains(where: { $0.status == "suggested" }) == true {
                            Toggle("Replace unaccepted suggestions in these days", isOn: $replaceDrafts)
                            Text("Accepted plans stay unchanged. Existing proposals and polls are replaced only after generation succeeds.").font(.footnote)
                        }
                        Text("Suggestions fill gaps around your existing plans. Everyone on this trip can see them.")
                        DisclosureGroup("View data being shared") {
                            Text("Destinations, dates, accommodation locations and planned activity names, times and places are shared with Anthropic. Locations are sent to Apple Maps to check travel. Booking references, private notes, documents, bills and member details are excluded.")
                            ForEach(tree, id: \.id) { node in
                                Text(node.name).bold()
                                Text(TripTree.days(of: node, in: lists).joined(separator: ", "))
                                ForEach(TripPlanEdits.plans(of: node), id: \.id) { plan in
                                    Text([plan.name, plan.dayDate, plan.place?.name].compactMap { $0 }.joined(separator: " · "))
                                }
                            }
                        }
                    }
                    if !ready {
                        Section("AI planning privacy") {
                            Text("Allow Clearlist to share this trip’s planning details with Anthropic to suggest an itinerary?")
                            Button(state?.alwaysAllow == true ? "Continue" : "Allow once") { consent("once") }
                                .accessibilityIdentifier("trip-ai-consent-once")
                            Button("Always allow for this trip") { consent("always") }
                                .accessibilityIdentifier("trip-ai-consent-always")
                            Text("Allow once covers this planning session. Always allow applies only to your account and this trip. Generation always requires your action.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }.disabled(busy || state?.available != true || days.isEmpty || (scope == "selected" && selectedDays.isEmpty))
                    } else {
                        Section("Interests") {
                            let options = state?.questions?.first(where: { $0.id == "interests" })?.options
                            if let options {
                                ForEach(options) { option in choice(option.label, id: option.id, values: $interests) }
                            } else {
                                ForEach(["food", "culture", "history", "nature", "shopping", "nightlife", "relaxation"], id: \.self) {
                                    choice($0.capitalized, id: $0, values: $interests)
                                }
                            }
                        }
                        Section("Getting around") {
                            choice("Walking", id: "walk", values: $transport)
                            choice("Own or rental car", id: "car", values: $transport)
                            choice("Taxis", id: "taxi", values: $transport)
                            choice("Public transport", id: "transit", values: $transport)
                            Stepper("Maximum walking: \(walking) minutes per day", value: $walking, in: 0...240, step: 15)
                        }
                        Section("Your day") {
                            Picker("Pace", selection: $pace) { ForEach(["relaxed", "balanced", "busy"], id: \.self) { Text($0.capitalized).tag($0) } }
                            Picker("Budget", selection: $budget) { ForEach(["low", "medium", "high"], id: \.self) { Text($0.capitalized).tag($0) } }
                            Stepper("Start: \(start):00", value: $start, in: 5...22)
                            Stepper("Finish: \(end):00", value: $end, in: 6...23)
                        }
                        Section("Avoid") {
                            choice("Crowds", id: "crowds", values: $avoid)
                            choice("Nightlife", id: "nightlife", values: $avoid)
                            choice("Strenuous activities", id: "strenuous", values: $avoid)
                            choice("Expensive attractions", id: "expensive", values: $avoid)
                            choice("Long walks", id: "long_walks", values: $avoid)
                        }
                        Section {
                            Button("Generate itinerary") { generate() }
                                .accessibilityIdentifier("trip-ai-submit")
                                .disabled(busy || transport.isEmpty || interests.isEmpty || end <= start)
                        }
                    }
                    if busy {
                        Section {
                            ProgressView("Preparing itinerary…")
                            if let run = state?.run {
                                Button("Cancel generation") { Task { await ai.act("cancel", root: root, lists: lists, context: context, fields: ["runId": run.id]) } }
                            }
                        }
                    }
                    if days.isEmpty { Text("Add trip dates before generating an itinerary.") }
                    if state?.available == false { Text("AI generation is currently unavailable. Existing suggestions remain available.") }
                    if let error = ai.error(root.id) { Text(error).foregroundStyle(.red) }
                    if state?.alwaysAllow == true {
                        Section { Button("Revoke AI sharing permission") { Task {
                            await ai.act("consent", root: root, lists: lists, context: context, fields: ["mode": "revoke"])
                            ready = false
                        } } }
                    }
                }
            }
            .onAppear { ready = state?.run?.status == "questions" && state?.questions != nil }
            .navigationTitle("Suggest itinerary")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
    private func choice(_ label: String, id: String, values: Binding<Set<String>>) -> some View {
        Toggle(label, isOn: Binding(get: { values.wrappedValue.contains(id) }, set: {
            if $0 { values.wrappedValue.insert(id) } else { values.wrappedValue.remove(id) }
        }))
    }
    private func consent(_ mode: String) {
        Task {
            do {
                try await ai.request("consent", root: root, lists: lists, context: context, fields: ["mode": mode])
                guard let run = state?.run else { return }
                try await ai.request("questions", root: root, lists: lists, context: context, fields: ["runId": run.id, "scope": scopeBody])
                ready = true
            } catch { ai.report(error, trip: root.id) }
        }
    }
    private func generate() {
        guard let run = state?.run else { return }
        Task {
            await ai.act("generate", root: root, lists: lists, context: context, fields: ["runId": run.id, "replaceIds": replaceDrafts ? (state?.suggestions.filter {
                $0.status == "suggested" && (scopeBody["listIds"] as? [String] ?? []).contains($0.listId) && (scopeBody["days"] as? [String] ?? []).contains($0.dayDate ?? "")
            }.map(\.id) ?? []) : [], "preferences": [
                "interests": interests.sorted(), "transport": transport.sorted(), "avoid": avoid.sorted(),
                "pace": pace, "budget": budget, "startHour": start, "endHour": end, "maxWalkMinutes": walking
            ]])
            if ai.state(root.id)?.run?.status == "ready" { dismiss() }
        }
    }
}

struct TripAIDraftCard: View {
    let draft: TripAISuggestion
    let root: ClearList
    let lists: [ClearList]
    @ObservedObject private var ai = TripAI.shared
    @Environment(\.modelContext) private var context
    @State private var editing = false
    @State private var confirmAccept = false
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("AI suggestion", systemImage: "sparkles").font(.app(.caption)).foregroundStyle(.secondary)
            Text(draft.name).font(.app(.headline))
            if let date = draft.start {
                Text(date, format: .dateTime.hour().minute())
                    .environment(\.timeZone, TimeZone(identifier: draft.zone) ?? .current)
                    .font(.app(.subheadline))
            }
            if let place = draft.place { Text(place.name).font(.app(.subheadline)) }
            Text(draft.reason).font(.app(.caption)).foregroundStyle(.secondary)
            if let travel = draft.travelMinutes { Text("Estimated travel: \(travel) min").font(.app(.caption)) }
            if draft.needsChecking { Label("Needs checking", systemImage: "exclamationmark.circle").font(.app(.caption)) }
            if draft.pollOpen {
                HStack {
                    Button { vote("yes") } label: { Label("Interested (\(draft.interested))", systemImage: draft.myVote == "yes" ? "hand.thumbsup.fill" : "hand.thumbsup") }
                    Button { vote("no") } label: { Label("Not for me (\(draft.notInterested))", systemImage: draft.myVote == "no" ? "hand.thumbsdown.fill" : "hand.thumbsdown") }
                }.font(.app(.caption))
            }
            if ai.state(root.id)?.canManage == true {
                HStack {
                    Button("Accept") { if draft.needsChecking { confirmAccept = true } else { action("decide", ["action": "accept"]) } }
                    Button("Edit") { editing = true }
                    Button("Discard", role: .destructive) { action("decide", ["action": "discard"]) }
                    Menu {
                        Button(draft.pollOpen ? "Close voting" : "Ask group to vote") { action("poll", ["open": !draft.pollOpen]) }
                    } label: { Image(systemName: "ellipsis") }.accessibilityLabel("Suggestion options")
                }.font(.app(.subheadline))
            }
        }
        .buttonStyle(.borderless)
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.current.surface.opacity(0.7), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.current.rule, style: StrokeStyle(lineWidth: 1, dash: [4])))
        .accessibilityIdentifier("trip-ai-suggestion-\(draft.id)")
        .disabled(ai.isBusy(root.id))
        .confirmationDialog("Accept suggestion?", isPresented: $confirmAccept) {
            Button("Accept") { action("decide", ["action": "accept", "acknowledgeChecks": true]) }
        } message: { Text("Opening hours and availability need checking. This is an estimate, not a booking.") }
        .sheet(isPresented: $editing) { TripAIEditSheet(draft: draft, root: root, lists: lists) }
    }
    private func vote(_ value: String) { action("vote", ["value": draft.myVote == value ? NSNull() : value as Any]) }
    private func action(_ op: String, _ fields: [String: Any]) {
        var body = fields; body["suggestionId"] = draft.id; body["revision"] = draft.revision
        Task { await ai.act(op, root: root, lists: lists, context: context, fields: body) }
    }
}

private struct TripAIEditSheet: View {
    let draft: TripAISuggestion
    let root: ClearList
    let lists: [ClearList]
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var start = Date()
    @State private var end = Date()
    @State private var mode = "walk"
    var body: some View {
        NavigationStack {
            Form {
                TextField("Activity", text: $name)
                DatePicker("Start", selection: $start)
                DatePicker("End", selection: $end)
                Picker("Travel", selection: $mode) { ForEach(["walk", "drive", "transit"], id: \.self) { Text($0.capitalized).tag($0) } }
                Text("Changing the activity, place or time requires fresh votes and a new schedule check.")
                if let error = TripAI.shared.error(root.id) { Text(error).foregroundStyle(.red) }
            }
            .environment(\.timeZone, TimeZone(identifier: draft.zone) ?? .current)
            .navigationTitle("Edit suggestion")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task {
                        await TripAI.shared.act("edit", root: root, lists: lists, context: context, fields: ["suggestionId": draft.id,
                            "revision": draft.revision, "changes": ["name": name,
                                "dayDate": TripTime.localDate(start, zone: TimeZone(identifier: draft.zone) ?? .current),
                                "startAt": ISO8601DateFormatter().string(from: start), "endAt": ISO8601DateFormatter().string(from: end), "travelMode": mode]])
                        if TripAI.shared.error(root.id) == nil { dismiss() }
                    } }.disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || end <= start)
                }
            }
            .onAppear { name = draft.name; start = draft.start ?? Date(); end = draft.end ?? start.addingTimeInterval(3600); mode = draft.travelMode }
        }
    }
}

struct TripAIDrafts: View {
    let node: ClearList
    let lists: [ClearList]
    let day: String?
    let before: ListItem?
    let plans: [ListItem]
    @ObservedObject private var ai = TripAI.shared
    var body: some View {
        let root = TripTree.root(of: node, in: lists) ?? node
        ForEach(ai.before(before, plans: plans, node: node, day: day)) { draft in
            TripAIDraftCard(draft: draft, root: root, lists: lists).padding(.horizontal, 16)
        }
    }
}

struct TripAIManagement: View {
    let root: ClearList
    let lists: [ClearList]
    @ObservedObject private var ai = TripAI.shared
    @Environment(\.modelContext) private var context
    @State private var transfer: TripAIState.Member?
    var body: some View {
        Section("Trip admins & AI privacy") {
            if let state = ai.state(root.id) {
                ForEach(state.members) { member in
                    HStack {
                        Text(member.name ?? "Member")
                        Spacer()
                        if member.id == state.ownerId { Text("Owner · Admin").foregroundStyle(.secondary) }
                        else if state.canManage {
                            Menu {
                                Button(state.adminIds.contains(member.id) ? "Remove admin" : "Make trip admin") {
                                    act("admin", ["memberId": member.id, "enabled": !state.adminIds.contains(member.id)])
                                }
                                if state.ownerId == SupabaseManager.shared.currentUserId?.lowercased() {
                                    Button("Transfer ownership") { transfer = member }
                                }
                            } label: { Text(state.adminIds.contains(member.id) ? "Admin" : member.role.capitalized) }
                        } else { Text(state.adminIds.contains(member.id) ? "Admin" : member.role.capitalized).foregroundStyle(.secondary) }
                    }
                }
                Text("Admins can generate AI itineraries, confirm suggestions, manage voting and appoint other admins. Making a viewer an admin also gives them editing access.")
                    .font(.footnote).foregroundStyle(.secondary)
                if state.alwaysAllow { Button("Revoke AI sharing permission") { act("consent", ["mode": "revoke"]) } }
            }
            if let error = ai.error(root.id) { Text(error).foregroundStyle(.red) }
        }
        .task { await ai.refresh(root: root, lists: lists, context: context) }
        .confirmationDialog("Transfer ownership?", isPresented: Binding(get: { transfer != nil }, set: { if !$0 { transfer = nil } })) {
            if let member = transfer {
                Button("Transfer to \(member.name ?? "member")") { act("transfer", ["memberId": member.id]); transfer = nil }
            }
        } message: { Text("The new owner gains ownership of the whole trip. You remain a trip admin. Plans and votes are preserved.") }
    }
    private func act(_ op: String, _ fields: [String: Any]) { Task { await ai.act(op, root: root, lists: lists, context: context, fields: fields) } }
}

struct TripAIDayActions: View {
    let node: ClearList
    let lists: [ClearList]
    let day: String?
    @ObservedObject private var ai = TripAI.shared
    @Environment(\.modelContext) private var context
    @State private var confirm = false
    private var root: ClearList { TripTree.root(of: node, in: lists) ?? node }
    var body: some View {
        if ai.state(root.id)?.canManage == true {
            let drafts = ai.drafts(node, day: day)
            let discarded = ai.state(root.id)?.suggestions.filter { $0.listId == node.id.uuidString.lowercased() && $0.dayDate == day && $0.status == "discarded" } ?? []
            if !drafts.isEmpty || !discarded.isEmpty {
                HStack {
                    if !drafts.isEmpty {
                        Button("Accept day") { confirm = true }
                        Button("Discard remaining") { decide(drafts, "discard") }
                    }
                    if let last = discarded.last {
                        Button("Undo discard") { Task { await ai.act("decide", root: root, lists: lists, context: context,
                            fields: ["suggestionId": last.id, "revision": last.revision, "action": "restore"]) } }
                    }
                }.font(.app(.caption)).buttonStyle(.borderless).padding(.horizontal, 16)
                    .disabled(ai.isBusy(root.id))
                    .confirmationDialog("Accept suggestions?", isPresented: $confirm) {
                        Button("Accept day") { decide(drafts, "accept") }
                    } message: { Text("Opening hours and availability need checking. These are estimates, not bookings.") }
            }
        }
    }
    private func decide(_ drafts: [TripAISuggestion], _ action: String) {
        Task { await ai.act("decideMany", root: root, lists: lists, context: context, fields: [
            "items": drafts.map { ["suggestionId": $0.id, "revision": $0.revision] as [String: Any] },
            "action": action, "acknowledgeChecks": true]) }
    }
}

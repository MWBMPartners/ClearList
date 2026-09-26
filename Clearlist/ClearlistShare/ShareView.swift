//
//  ShareView.swift
//  ClearlistShare
//
//  SwiftUI share sheet:
//  • shows detected items from the page title / URL
//  • lets the user pick a destination list
//  • queues the import via AppGroupService for the main app to process
//

#if canImport(UIKit) && !os(watchOS)
import SwiftUI

// MARK: - Share View

struct ShareView: View {

    // Shared page metadata from the extension context.
    let pageTitle: String
    let pageURL:   URL?
    let onComplete: () -> Void
    let onCancel:   () -> Void

    // MARK: State

    @State private var lists:          [ListSummary] = []
    @State private var selectedListID: String        = ""
    @State private var items:          [EditableItem] = []
    @State private var recipeName:     String         = ""
    @State private var queueScope: String?
    @State private var queueError: String?
    @State private var isAdding:       Bool           = false

    // Travel detection state
    @State private var isTravelBooking = false
    @State private var travelDestination = ""
    @State private var travelStartDate = Date()
    @State private var travelEndDate = Calendar.current.date(byAdding: .day, value: 5, to: Date()) ?? Date()
    @State private var travelTripType: String = "city"

    // MARK: Body

    var body: some View {
        NavigationStack {
            if isTravelBooking {
                travelBookingForm
            } else {
                itemImportForm
            }
        }
        .alert("Couldn’t Save Changes", isPresented: .init(get: { queueError != nil }, set: { if !$0 { queueError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(queueError ?? "") }
    }

    // MARK: - Travel Booking Form

    private var travelBookingForm: some View {
        Form {
            Section {
                HStack(spacing: 10) {
                    Text("✈️")
                        .font(.system(size: 28))
                    Text("Travel Booking Detected")
                        .font(.headline)
                }
            }

            Section("Trip Details") {
                TextField("Destination", text: $travelDestination)
                DatePicker("Start Date", selection: $travelStartDate, displayedComponents: .date)
                DatePicker("End Date", selection: $travelEndDate, displayedComponents: .date)

                Picker("Trip Type", selection: $travelTripType) {
                    Text("Beach").tag("beach")
                    Text("City").tag("city")
                    Text("Business").tag("business")
                    Text("Adventure").tag("adventure")
                    Text("Ski").tag("ski")
                    Text("Camping").tag("camping")
                    Text("Road Trip").tag("roadTrip")
                    Text("Cruise").tag("cruise")
                    Text("Family").tag("family")
                    Text("General").tag("general")
                }
            }

            Section {
                Button {
                    switchToItemImport()
                } label: {
                    Label("Switch to Item Import", systemImage: "list.bullet")
                        .foregroundStyle(.blue)
                }
            }
        }
        .navigationTitle("Travel Booking")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel", action: onCancel)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Create Packing List") {
                    createTravelImport()
                }
                .bold()
                .disabled(travelDestination.isEmpty || isAdding)
            }
        }
    }

    // MARK: - Item Import Form

    private var itemImportForm: some View {
        Form {
            // ── Destination list ──────────────────────────────────────
            if lists.isEmpty {
                Section {
                    Text("No lists found. Open Clearlist first to sync your lists.")
                        .foregroundStyle(.secondary)
                        .font(.footnote)
                }
            } else {
                Section("Add to") {
                    Picker("List", selection: $selectedListID) {
                        ForEach(lists) { list in
                            Label(list.name, systemImage: "list.bullet")
                                .tag(list.id)
                        }
                    }
                    .pickerStyle(.menu)
                }
            }

            // ── Recipe attribution ────────────────────────────────────
            Section("From recipe (optional)") {
                TextField("e.g. Tikka Masala", text: $recipeName)
            }

            // ── Items ─────────────────────────────────────────────────
            Section("Items to add") {
                ForEach($items) { $item in
                    HStack {
                        Toggle(isOn: $item.isSelected) {
                            Text(item.name)
                                .strikethrough(!item.isSelected, color: .secondary)
                                .foregroundStyle(item.isSelected ? .primary : .secondary)
                        }
                        .toggleStyle(.checkmark)
                    }
                }

                Button("Add item") {
                    items.append(EditableItem(name: ""))
                }
                .font(.subheadline)
            }
        }
        .navigationTitle("Add to Clearlist")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel", action: onCancel)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Add") {
                    addItems()
                }
                .bold()
                .disabled(selectedListID.isEmpty || !items.contains { $0.isSelected && !$0.name.isEmpty } || isAdding)
            }
        }
        .onAppear {
            setupInitialState()
        }
    }

    // MARK: - Setup

    private func setupInitialState() {
        do { queueScope = try AppGroupService.activeAccountScope() }
        catch { queueError = error.localizedDescription }
        lists = AppGroupService.readLists()
        selectedListID = lists.first?.id ?? ""

        // Seed items from the page title — split on commas / newlines as a heuristic.
        let seed = pageTitle.isEmpty ? (pageURL?.lastPathComponent.replacingOccurrences(of: "-", with: " ") ?? "") : pageTitle

        // Check if shared text looks like a travel booking
        if detectTravelBooking(from: seed) {
            return // travel form is shown instead
        }

        let split = seed
            .components(separatedBy: CharacterSet(charactersIn: ",\n"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        if split.count > 1 {
            items = split.map { EditableItem(name: $0) }
        } else {
            // Single title — offer it as one item with the title as the recipe name.
            items = [EditableItem(name: seed.isEmpty ? "" : seed)]
            recipeName = pageURL?.host ?? ""
        }
    }

    // MARK: - Travel Detection

    private func detectTravelBooking(from text: String) -> Bool {
        let lower = text.lowercased()

        let travelKeywords = [
            "flight", "boarding pass", "e-ticket", "itinerary",
            "booking confirmation", "reservation", "hotel",
            "airbnb", "check-in", "departure", "arrival",
            "american airlines", "delta", "united", "southwest",
            "jetblue", "british airways", "lufthansa", "emirates",
            "ryanair", "marriott", "hilton", "hyatt",
        ]

        let isTravelRelated = travelKeywords.contains { lower.contains($0) }
        guard isTravelRelated else { return false }

        isTravelBooking = true

        // Try to extract destination from the text
        let destPatterns = ["trip to ", "flight to ", "flying to ", "travel to "]
        for pattern in destPatterns {
            if let range = lower.range(of: pattern) {
                let after = String(text[range.upperBound...])
                let cleaned = after.components(separatedBy: CharacterSet.newlines).first ?? after
                let words = cleaned.trimmingCharacters(in: .whitespaces)
                    .split(separator: " ").prefix(3).joined(separator: " ")
                if !words.isEmpty {
                    travelDestination = words
                    break
                }
            }
        }

        // Infer trip type
        let tripTypeMapping: [(keywords: [String], type: String)] = [
            (["beach", "resort", "surf"], "beach"),
            (["conference", "meeting", "business"], "business"),
            (["hike", "trek", "adventure"], "adventure"),
            (["ski", "snowboard", "slopes"], "ski"),
            (["camp", "tent", "trail"], "camping"),
            (["cruise", "ship", "sail"], "cruise"),
        ]
        for entry in tripTypeMapping {
            if entry.keywords.contains(where: { lower.contains($0) }) {
                travelTripType = entry.type
                break
            }
        }

        return true
    }

    private func switchToItemImport() {
        isTravelBooking = false
    }

    private func createTravelImport() {
        guard !travelDestination.isEmpty else { return }
        isAdding = true

        let month = Calendar.current.component(.month, from: travelStartDate)
        let weather = inferWeatherForShare(destination: travelDestination, month: month)

        let travelItem = TravelImportItem(
            destination: travelDestination,
            startDate: travelStartDate,
            endDate: travelEndDate,
            tripTypeRaw: travelTripType,
            weatherCategoryRaw: weather,
            rawText: pageTitle
        )
        do {
            guard let queueScope else { throw AppGroupInboxError.unavailable }
            try AppGroupService.enqueueTravelImport(travelItem, accountScope: queueScope)
            onComplete()
        } catch { queueError = error.localizedDescription; isAdding = false }
    }

    /// Lightweight weather inference for the share extension (no EventKit dependency).
    private func inferWeatherForShare(destination: String, month: Int) -> String {
        let lower = destination.lowercased()

        let tropical = ["hawaii", "bali", "cancun", "maldives", "thailand", "caribbean", "miami", "puerto rico"]
        let warm = ["los angeles", "barcelona", "greece", "dubai", "sydney", "austin", "san diego", "rome", "lisbon"]
        let cold = ["new york", "chicago", "iceland", "stockholm", "copenhagen", "oslo", "helsinki", "munich", "denver"]
        let arctic = ["alaska", "anchorage", "tromsø", "svalbard", "rovaniemi"]

        if tropical.contains(where: { lower.contains($0) }) { return "tropical" }
        if warm.contains(where: { lower.contains($0) }) { return "warm" }
        if cold.contains(where: { lower.contains($0) }) { return "cold" }
        if arctic.contains(where: { lower.contains($0) }) { return "arctic" }

        switch month {
        case 6, 7, 8:  return "warm"
        case 12, 1, 2: return "cold"
        default:        return "mild"
        }
    }

    // MARK: - Add

    private func addItems() {
        guard !selectedListID.isEmpty else { return }
        isAdding = true

        let selected = items.filter { $0.isSelected && !$0.name.isEmpty }
        let entry = ImportQueueItem(
            listID:       selectedListID,
            items:        selected.map { ImportItem(name: $0.name) },
            recipeSource: recipeName.isEmpty ? nil : recipeName,
            addedAt:      Date()
        )
        do {
            guard let scope = lists.first(where: { $0.id == selectedListID })?.accountScope else { throw AppGroupInboxError.accountChanged }
            try AppGroupService.enqueue(entry, accountScope: scope)
            onComplete()
        } catch { queueError = error.localizedDescription; isAdding = false }
    }
}

// MARK: - Editable Item

private struct EditableItem: Identifiable {
    let id = UUID()
    var name:       String
    var isSelected: Bool = true
}

// MARK: - Checkmark Toggle Style

private struct CheckmarkToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button {
            configuration.isOn.toggle()
        } label: {
            HStack {
                Image(systemName: configuration.isOn ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(configuration.isOn ? .blue : .secondary)
                configuration.label
            }
        }
        .buttonStyle(.plain)
    }
}

private extension ToggleStyle where Self == CheckmarkToggleStyle {
    static var checkmark: CheckmarkToggleStyle { CheckmarkToggleStyle() }
}
#endif

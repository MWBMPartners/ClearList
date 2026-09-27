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
    @FocusState private var focusedItemID: UUID?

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
        // Once per share: re-running on each form appearance would re-detect travel
        // and undo "Switch to Item Import".
        .task { setupInitialState() }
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
                    isTravelBooking = false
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
                        Button {
                            item.isSelected.toggle()
                        } label: {
                            Image(systemName: item.isSelected ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(item.isSelected ? .blue : .secondary)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(item.isSelected ? "Don’t add \(item.name)" : "Add \(item.name)")

                        TextField("Item name", text: $item.name)
                            .focused($focusedItemID, equals: item.id)
                            .strikethrough(!item.isSelected, color: .secondary)
                            .foregroundStyle(item.isSelected ? .primary : .secondary)
                    }
                }

                Button("Add item") {
                    let item = EditableItem(name: "")
                    items.append(item)
                    focusedItemID = item.id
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
                .disabled(selectedListID.isEmpty || selectedItemNames.isEmpty || isAdding)
            }
        }
    }

    // MARK: - Setup

    private func setupInitialState() {
        do { queueScope = try AppGroupService.activeAccountScope() }
        catch { queueError = error.localizedDescription }
        lists = AppGroupService.readLists()
        selectedListID = lists.first?.id ?? ""

        // Seed items from the page title — split on commas / newlines as a heuristic.
        // Seeded even for travel text so "Switch to Item Import" has something to edit.
        let seed = pageTitle.isEmpty ? (pageURL?.lastPathComponent.replacingOccurrences(of: "-", with: " ") ?? "") : pageTitle
        detectTravelBooking(from: seed)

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

    /// Shows the travel form, pre-filled, when the shared text looks like a booking.
    private func detectTravelBooking(from text: String) {
        guard TravelParsing.isTravelText(text) else { return }
        isTravelBooking = true
        travelDestination = TravelParsing.destination(in: text) ?? ""
        travelTripType = TravelParsing.tripTypeRaw(from: text)
    }

    private func createTravelImport() {
        guard !travelDestination.isEmpty else { return }
        isAdding = true

        let month = Calendar.current.component(.month, from: travelStartDate)
        let weather = TravelParsing.weatherRaw(destination: travelDestination, month: month)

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

    // MARK: - Add

    /// Ticked rows with a name; blank rows (e.g. an unused "Add item") are ignored.
    private var selectedItemNames: [String] {
        items.filter(\.isSelected)
            .map { $0.name.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    private func addItems() {
        guard !selectedListID.isEmpty else { return }
        isAdding = true

        let entry = ImportQueueItem(
            listID:       selectedListID,
            items:        selectedItemNames.map { ImportItem(name: $0) },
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
#endif

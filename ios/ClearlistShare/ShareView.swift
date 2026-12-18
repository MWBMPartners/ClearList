//
//  ShareView.swift
//  ClearlistShare
//
//  SwiftUI share sheet:
//  • shows detected items from the page title / URL
//  • lets the user pick a destination list
//  • queues the import via AppGroupService for the main app to process
//
//  With smart filing on, `SmartInboxSaveView` replaces all of it: no prompt, just a brief
//  "Saved on Device" confirmation after the outbox write.
//

#if canImport(UIKit) && !os(watchOS)
import SwiftUI
import Combine

// MARK: - Share View

struct ShareView: View {

    // Shared page metadata from the extension context.
    let pageTitle: String
    let pageURL:   URL?
    /// What "Import into a Trip" would queue: the shared text, or a PDF already copied into the app group.
    var booking:   SharedBooking = SharedBooking()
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
    @State private var bookingSaved    = false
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
            if bookingSaved {
                bookingSavedView
            } else if booking.isPDF {
                bookingFileForm
            } else if isTravelBooking {
                travelBookingForm
            } else {
                itemImportForm
            }
        }
        // Once per share: re-running on each form appearance would re-detect travel
        // and undo "Switch to Item Import".
        .task { setupInitialState() }
        .alert("Couldn't Save Changes", isPresented: .init(get: { queueError != nil }, set: { if !$0 { queueError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(queueError ?? "") }
    }

    // MARK: - Travel Booking Form

    private var travelBookingForm: some View {
        Form {
            if canImportBookingText { importBookingSection }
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
                DatePicker("End Date", selection: $travelEndDate, in: travelStartDate..., displayedComponents: .date)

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
                    Text("No lists found. Open ClearList first to sync your lists.")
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
            Section("From Recipe (Optional)") {
                TextField("e.g. Tikka Masala", text: $recipeName)
            }

            // ── Items ─────────────────────────────────────────────────
            Section("Items to Add") {
                ForEach($items) { $item in
                    HStack {
                        Button {
                            item.isSelected.toggle()
                        } label: {
                            Image(systemName: item.isSelected ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(item.isSelected ? .blue : .secondary)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        // A 44 pt tap target that reaches into the row's padding, so the row stays its height
                        // and the circle stays where it was.
                        .padding(.vertical, -11)
                        .padding(.leading, -11)
                        .accessibilityLabel(item.isSelected ? "Don't add \(item.name)" : "Add \(item.name)")

                        TextField("Item name", text: $item.name)
                            .focused($focusedItemID, equals: item.id)
                            .strikethrough(!item.isSelected, color: .secondary)
                            .foregroundStyle(item.isSelected ? .primary : .secondary)
                    }
                }

                Button("Add Item") {
                    let item = EditableItem(name: "")
                    items.append(item)
                    focusedItemID = item.id
                }
                .font(.subheadline)
            }

            if canImportBookingText { importBookingSection }
        }
        .navigationTitle("Add to ClearList")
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

    // MARK: - Import into a Trip (M9b §1.12)

    /// Shared text of at least 20 characters (not a link) can be read as a booking.
    private var canImportBookingText: Bool {
        pageURL == nil && (booking.text.map { BookingInbox.prepare($0).text.utf16.count >= 20 } ?? false)
    }

    private var importBookingSection: some View {
        Section {
            Button { importBooking() } label: { Label("Import into a Trip", systemImage: "suitcase.rolling") }
                .disabled(isAdding)
                .accessibilityIdentifier("share-import-booking")
        }
    }

    /// A shared PDF replaces both forms.
    private var bookingFileForm: some View {
        Form {
            Section {
                Text(verbatim: booking.pdfName ?? "PDF")
                    .lineLimit(2)
                if booking.pdfTooLarge {
                    Text("This PDF is too large to import (over 10 MB).")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("share-booking-too-large")
                }
            }
            if booking.pdfFile != nil { importBookingSection }
        }
        .navigationTitle("Import Booking")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel", action: onCancel)
            }
        }
    }

    private var bookingSavedView: some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill").font(.system(size: 44)).foregroundStyle(.green)
            Text("Saved for ClearList").font(.headline)
            Text("Open ClearList to review the booking and add it to a trip.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Done", action: onComplete)
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("share-booking-done")
        }
        .padding()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("share-booking-saved")
    }

    private func importBooking() {
        guard !isAdding else { return }
        isAdding = true
        do {
            guard let queueScope else { throw AppGroupInboxError.unavailable }
            guard let item = BookingInbox.shareItem(text: booking.isPDF ? nil : booking.text, pdfFile: booking.pdfFile,
                                                    pdfName: booking.pdfName) else {
                isAdding = false
                return
            }
            try AppGroupService.enqueueBookingImport(item, accountScope: queueScope)
            bookingSaved = true
        } catch { queueError = error.localizedDescription; isAdding = false }
    }

    // MARK: - Setup

    private func setupInitialState() {
        do { queueScope = try AppGroupService.activeAccountScope() }
        catch { queueError = error.localizedDescription }
        lists = AppGroupService.readLists()
        // The list Siri, the widget and the Watch call "my list", when it's there.
        selectedListID = ListSummary.defaultDestinationID(in: lists, groceryID: AppGroupService.readGroceryListID())

        // Seed items from the page title — split on commas / newlines as a heuristic.
        // Seeded even for travel text so "Switch to Item Import" has something to edit.
        let seed = ShareSeed.text(pageTitle: pageTitle, pageURL: pageURL)
        detectTravelBooking(from: seed)

        // Capped: a long article must not become thousands of rows in a memory-limited extension.
        let split = ShareSeed.names(from: seed, maxItems: Self.maxSeededItems, maxNameLength: Self.maxSeededNameLength)

        if split.count > 1 {
            items = split.map { EditableItem(name: $0) }
        } else {
            // Single title — offer it as one item with the title as the recipe name.
            items = [EditableItem(name: String(seed.prefix(Self.maxSeededNameLength)))]
            recipeName = pageURL?.host ?? ""
        }
    }

    private static let maxSeededItems = 100
    private static let maxSeededNameLength = 200

    // MARK: - Travel Detection

    /// Shows the travel form, pre-filled, when the shared text looks like a booking: a
    /// strong sign or two weaker ones, so a holiday recipe stays an item import.
    private func detectTravelBooking(from text: String) {
        guard TravelParsing.isLikelyBooking(text) else { return }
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
            // A trip can't end before it starts.
            endDate: max(travelEndDate, travelStartDate),
            tripTypeRaw: travelTripType,
            weatherCategoryRaw: weather,
            // Reference only; kept short so the shared inbox stays small.
            rawText: String(pageTitle.prefix(2_000))
        )
        do {
            guard let queueScope else { throw AppGroupInboxError.unavailable }
            try AppGroupService.enqueueTravelImport(travelItem, accountScope: queueScope)
            onComplete()
        } catch { queueError = error.localizedDescription; isAdding = false }
    }

    // MARK: - Add

    /// Ticked rows with a name; blank rows (e.g. an unused "Add Item") are ignored.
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

// MARK: - Smart Inbox confirmation

/// What the smart-filing share sheet shows while and after it saves.
@MainActor
final class SmartInboxShareModel: ObservableObject {
    enum Phase: Equatable { case saving, saved, savedWithProblems(String), failed(String), off }

    @Published private(set) var phase: Phase = .saving
    @Published private(set) var savedCount = 0

    /// Images and screenshots can only be saved with smart filing on.
    func showOff() { phase = .off }

    /// Guest mode: Smart Inbox has no account to send to.
    func showSignInRequired() { phase = .failed(InboxOutbox.signInMessage) }

    func finish(_ report: InboxShareReport) {
        savedCount = report.savedCount
        if report.savedCount == 0 {
            phase = .failed(report.tooLarge > 0 ? "That file is too large. The limit is 10 MB."
                            : report.unsupported > 0 ? "ClearList can't read this type of file yet."
                            : "ClearList couldn't save this. Try again.")
        } else if report.hasProblems {
            var left: [String] = []
            if report.tooLarge > 0 { left.append("\(report.tooLarge) too large") }
            if report.unsupported > 0 { left.append("\(report.unsupported) not supported") }
            if report.skipped + report.failed > 0 { left.append("\(report.skipped + report.failed) not saved") }
            phase = .savedWithProblems(left.joined(separator: ", ") + ".")
        } else {
            phase = .saved
        }
    }
}

/// "Saved on Device", never "Received": the server hasn't confirmed anything yet.
struct SmartInboxSaveView: View {
    @ObservedObject var model: SmartInboxShareModel
    let onDone: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            switch model.phase {
            case .saving:
                ProgressView()
                Text("Saving…").font(.headline)
            case .saved:
                saved(detail: "ClearList sends it when it can.")
            case .savedWithProblems(let detail):
                saved(detail: detail)
                Button("Done", action: onDone).buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-share-done")
            case .off:
                Image(systemName: "tray").font(.system(size: 44)).foregroundStyle(.secondary)
                Text("Smart Filing Is Off").font(.headline)
                Text("Turn it on in ClearList Settings to save images and screenshots.")
                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                Button("Done", action: onDone).buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-share-done")
            case .failed(let message):
                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 44)).foregroundStyle(.orange)
                Text("Couldn't Save").font(.headline)
                Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                Button("Done", action: onDone).buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-share-done")
            }
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-share-status")
    }

    private func saved(detail: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill").font(.system(size: 44)).foregroundStyle(.green)
            Text("Saved on Device").font(.headline).accessibilityIdentifier("inbox-share-saved")
            Text(detail).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
    }
}

// MARK: - Editable Item

private struct EditableItem: Identifiable {
    let id = UUID()
    var name:       String
    var isSelected: Bool = true
}
#endif

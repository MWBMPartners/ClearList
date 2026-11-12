//
//  ViewsStoreLocationsView.swift
//  Clearlist
//
//  Settings sub-view for managing saved store locations
//  used for geo-fenced arrival notifications.
//

import SwiftUI
import SwiftData

struct StoreLocationsView: View {
    @Environment(\.modelContext) private var modelContext

    @Query(sort: \StoreLocation.lastVisitedAt, order: .reverse)
    private var stores: [StoreLocation]

    @Query(
        filter: #Predicate<ClearList> { $0.isArchived == false && $0.parentListID == nil },
        sort: \ClearList.updatedAt, order: .reverse
    ) private var storedLists: [ClearList]
    private var lists: [ClearList] { storedLists.filter { $0.isVisibleToCurrentAccount } }

    @StateObject private var locationService = LocationService.shared

    @State private var showAddStore = false
    @State private var newStoreName = ""
    @State private var locationProblem: LocationProblem?

    private enum LocationProblem {
        case denied, needsAlways, noFix

        var message: String {
            switch self {
            case .denied:
                return "Location access is off for Clearlist. Turn it on in Settings to save stores and get arrival alerts."
            case .needsAlways:
                return "Arrival alerts need location access set to \u{201C}Always\u{201D}. You can change this in Settings."
            case .noFix:
                return "Couldn't find your current location. Check your signal and try again."
            }
        }
    }

    var body: some View {
        List {
            Group {
                // Authorization status
                if !locationService.isAuthorized {
                    Section {
                        VStack(alignment: .leading, spacing: 8) {
                            Label("Location Access Required", systemImage: "location.slash")
                                .font(.app(.subheadline))
                                .fontWeight(.medium)
                            Text("Enable location access to get notified when you arrive at a saved store.")
                                .font(.app(.caption))
                                .foregroundStyle(.secondary)
                            Button("Enable Location") {
                                if locationService.isDenied {
                                    locationProblem = .denied
                                } else {
                                    locationService.enableArrivalAlerts()
                                }
                            }
                            .font(.app(.subheadline))
                        }
                        .padding(.vertical, 4)
                    }
                } else if !locationService.canSendArrivalAlerts {
                    Section {
                        VStack(alignment: .leading, spacing: 8) {
                            Label("Arrival Alerts Off", systemImage: "bell.slash")
                                .font(.app(.subheadline))
                                .fontWeight(.medium)
                            Text("Arrival alerts need location set to \u{201C}Always\u{201D} so ClearList can notice when you reach a store.")
                                .font(.app(.caption))
                                .foregroundStyle(.secondary)
                            Button("Turn On Arrival Alerts") {
                                if locationService.arrivalAlertsNeedSettings {
                                    locationProblem = .needsAlways
                                } else {
                                    locationService.enableArrivalAlerts()
                                }
                            }
                            .font(.app(.subheadline))
                        }
                        .padding(.vertical, 4)
                    }
                }
    
                // Saved stores
                if stores.isEmpty {
                    Section {
                        VStack(spacing: 12) {
                            Image(systemName: "mappin.circle")
                                .font(.app(size: 36))
                                .foregroundStyle(.secondary)
                            Text("No saved stores")
                                .font(.app(.subheadline))
                                .foregroundStyle(.secondary)
                            Text("Stores can be saved after completing a shopping session, or added manually below.")
                                .font(.app(.caption))
                                .foregroundStyle(.tertiary)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 16)
                    }
                } else {
                    Section("Saved Stores") {
                        ForEach(stores) { store in
                            storeRow(store)
                        }
                        .onDelete(perform: deleteStores)
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("Store Locations")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    if locationService.isDenied {
                        locationProblem = .denied
                    } else {
                        showAddStore = true
                    }
                } label: {
                    Image(systemName: "plus")
                }
            }
        }
        .alert("Add Store", isPresented: $showAddStore) {
            TextField("Store name", text: $newStoreName)
            Button("Use Current Location") {
                addStoreAtCurrentLocation()
            }
            Button("Cancel", role: .cancel) {
                newStoreName = ""
            }
        } message: {
            Text("Save your current location as a store for arrival notifications.")
        }
        .alert("Location Unavailable", isPresented: .init(
            get: { locationProblem != nil },
            set: { if !$0 { locationProblem = nil } }
        ), presenting: locationProblem) { problem in
            #if canImport(UIKit)
            if problem != .noFix {
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                }
            }
            #endif
            Button("OK", role: .cancel) {}
        } message: { problem in
            Text(problem.message)
        }
    }

    // MARK: - Store Row

    private func storeRow(_ store: StoreLocation) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "mappin.circle.fill")
                    .foregroundStyle(.red)
                Text(store.name)
                    .font(.app(size: 15, weight: .semibold))
                Spacer()
                if let visited = store.lastVisitedAt {
                    Text(visited, style: .relative)
                        .font(.app(.caption))
                        .foregroundStyle(.tertiary)
                }
            }

            // Linked list picker. Every selection needs a tag: a store can still be linked
            // to a list that has since been archived, deleted or retyped.
            let groceryLists = lists.filter { $0.listType == .grocery }
            Picker("Linked List", selection: linkedListBinding(for: store)) {
                Text("None").tag(UUID?.none)
                ForEach(groceryLists) { list in
                    Text(list.name).tag(Optional(list.id))
                }
                if let linked = store.linkedListID, !groceryLists.contains(where: { $0.id == linked }) {
                    Text("Unavailable list").tag(Optional(linked))
                }
            }
            .font(.app(.caption))
        }
        .padding(.vertical, 2)
    }

    /// A store deleted meanwhile (another device, via sync) is neither read nor written.
    private func linkedListBinding(for store: StoreLocation) -> Binding<UUID?> {
        Binding(
            get: { ListViewSafety.isAvailable(store, in: modelContext) ? store.linkedListID : nil },
            set: { if ListViewSafety.isAvailable(store, in: modelContext) { store.linkedListID = $0 } }
        )
    }

    // MARK: - Actions

    private func deleteStores(at offsets: IndexSet) {
        // Resolve every row first, and only ones still listed: a sync can change `stores` under the gesture.
        let doomed = offsets.compactMap { stores.indices.contains($0) ? stores[$0] : nil }
        for store in doomed { modelContext.delete(store) }
        try? modelContext.save()
        LocationService.shared.registerGeofences()
    }

    private func addStoreAtCurrentLocation() {
        let name = newStoreName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { newStoreName = ""; return }

        #if canImport(UIKit)
        LocationService.shared.requestCurrentLocation { location in
            guard let location else {
                locationProblem = LocationService.shared.isDenied ? .denied : .noFix
                return
            }
            LocationService.shared.saveStore(
                name: name,
                location: location,
                linkedListID: nil
            )
        }
        #endif

        newStoreName = ""
    }
}

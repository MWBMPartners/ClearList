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
        filter: #Predicate<ClearList> { $0.isArchived == false },
        sort: \ClearList.updatedAt, order: .reverse
    ) private var storedLists: [ClearList]
    private var lists: [ClearList] { storedLists.filter { $0.isVisibleToCurrentAccount } }

    @StateObject private var locationService = LocationService.shared

    @State private var showAddStore = false
    @State private var newStoreName = ""
    @State private var selectedListID: UUID?

    var body: some View {
        List {
            // Authorization status
            if !locationService.isAuthorized {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label("Location Access Required", systemImage: "location.slash")
                            .font(.subheadline)
                            .fontWeight(.medium)
                        Text("Enable location access to get notified when you arrive at a saved store.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Button("Enable Location") {
                            locationService.enableArrivalAlerts()
                        }
                        .font(.subheadline)
                    }
                    .padding(.vertical, 4)
                }
            } else if !locationService.canSendArrivalAlerts {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label("Arrival Alerts Off", systemImage: "bell.slash")
                            .font(.subheadline)
                            .fontWeight(.medium)
                        Text("Arrival alerts need location set to \u{201C}Always\u{201D} so ClearList can notice when you reach a store.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Button("Turn On Arrival Alerts") {
                            locationService.enableArrivalAlerts()
                        }
                        .font(.subheadline)
                    }
                    .padding(.vertical, 4)
                }
            }

            // Saved stores
            if stores.isEmpty {
                Section {
                    VStack(spacing: 12) {
                        Image(systemName: "mappin.circle")
                            .font(.system(size: 36))
                            .foregroundStyle(.secondary)
                        Text("No saved stores")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                        Text("Stores can be saved after completing a shopping session, or added manually below.")
                            .font(.caption)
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
        .navigationTitle("Store Locations")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showAddStore = true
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
    }

    // MARK: - Store Row

    private func storeRow(_ store: StoreLocation) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: "mappin.circle.fill")
                    .foregroundStyle(.red)
                Text(store.name)
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                if let visited = store.lastVisitedAt {
                    Text(visited, style: .relative)
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                }
            }

            // Linked list picker
            Picker("Linked List", selection: linkedListBinding(for: store)) {
                Text("None").tag(UUID?.none)
                ForEach(lists.filter { $0.listType == .grocery }) { list in
                    Text("\(list.emoji) \(list.name)").tag(Optional(list.id))
                }
            }
            .font(.caption)
        }
        .padding(.vertical, 2)
    }

    private func linkedListBinding(for store: StoreLocation) -> Binding<UUID?> {
        Binding(
            get: { store.linkedListID },
            set: { store.linkedListID = $0 }
        )
    }

    // MARK: - Actions

    private func deleteStores(at offsets: IndexSet) {
        for index in offsets {
            modelContext.delete(stores[index])
        }
        LocationService.shared.registerGeofences()
    }

    private func addStoreAtCurrentLocation() {
        let name = newStoreName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { newStoreName = ""; return }

        #if canImport(UIKit)
        LocationService.shared.requestCurrentLocation { location in
            guard let location else { return }
            LocationService.shared.saveStore(
                name: name,
                location: location,
                linkedListID: selectedListID
            )
        }
        #endif

        newStoreName = ""
        selectedListID = nil
    }
}

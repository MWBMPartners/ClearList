//
//  ViewsAddToTripSheet.swift
//  Clearlist
//
//  "Add to Trip…" (holiday plan M5, docs/plans/designs/M5-trips.md §6.2): files a personal, childless list under a
//  trip or one of its stops (depth < 3) as a new stop.
//

import SwiftData
import SwiftUI

struct AddToTripSheet: View {
    let list: ClearList

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Query(filter: #Predicate<ClearList> { $0.layout == "itinerary" }, sort: \ClearList.name) private var itineraries: [ClearList]

    private var roots: [ClearList] {
        TripTree.uniqueLists(itineraries.filter { !$0.isDeleted && !$0.isArchived && $0.parentListID == nil && $0.id != list.id && $0.isVisibleToCurrentAccount })
    }

    var body: some View {
        NavigationStack {
            Group {
                if roots.isEmpty {
                    ContentUnavailableView("No Trips Yet", systemImage: "signpost.right.and.left",
                                           description: Text("Make a list a trip first, then add lists to it."))
                } else {
                    List {
                        ForEach(roots, id: \.id) { root in
                            let tree = TripTree.tree(rootID: root.id, in: itineraries + [root])
                            ForEach(tree.filter { TripTree.depth(of: $0, in: tree) < TripLayout.maxDepth }, id: \.id) { parent in
                                Button { add(to: parent, tree: tree) } label: {
                                    Label(parent.name, systemImage: parent.isStop ? "mappin" : "signpost.right.and.left")
                                        .padding(.leading, CGFloat(TripTree.depth(of: parent, in: tree) - 1) * 16)
                                }
                                .disabled(!TripTree.canAddChild(to: parent, in: tree) || !parent.canShapeTree)
                                .accessibilityIdentifier("add-to-trip-\(parent.id.uuidString.lowercased())")
                            }
                        }
                        .styledRow()
                    }
                    .styledList()
                }
            }
            .navigationTitle("Add to Trip")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
        }
    }

    private func add(to parent: ClearList, tree: [ClearList]) {
        let all = tree + [list]
        guard TripTreeEdits.moveIntoTrip(list, under: parent, lists: all) else { return }
        try? modelContext.save()
        SharedListSyncEngine.shared.treeListAdded(list)
        dismiss()
    }
}

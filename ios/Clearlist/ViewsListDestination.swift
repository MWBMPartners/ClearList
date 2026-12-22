//
//  ViewsListDestination.swift
//  Clearlist
//
//  The screen a list opens on, wherever it is opened from: a trip's own screen, a group's page, or the list.
//

import SwiftUI

struct ListDestination: View {
    let list: ClearList
    /// Opens a list inside a group.
    let onOpen: (ClearList) -> Void

    // An identity per list, so opening another over this one never inherits its state.
    var body: some View {
        if list.isTripNode {
            TripRootView(rootID: list.treeRootID)
                .id(list.treeRootID)
        } else if list.isGroup {
            GroupPage(group: list, onOpen: onOpen)
                .id(list.id)
        } else {
            ListDetailView(list: list)
                .id(list.id)
        }
    }
}

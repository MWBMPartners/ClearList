//
//  ViewsListDestination.swift
//  Clearlist
//
//  The screen a list opens on, wherever it is opened from: a trip's own screen, a group's page, or the list.
//

import SwiftUI

struct ListDestination: View, Equatable {
    let list: ClearList
    /// Opens a list inside a group.
    let onOpen: (ClearList) -> Void
    private nonisolated let id: ObjectIdentifier
    private let shownFor = ShownFor.now

    init(list: ClearList, onOpen: @escaping (ClearList) -> Void) {
        self.list = list
        self.onOpen = onOpen
        id = ObjectIdentifier(list)
    }

    /// With `.equatable()`, the screen behind an open list can be drawn again without drawing the list again too.
    nonisolated static func == (one: Self, other: Self) -> Bool { one.id == other.id && one.shownFor == other.shownFor }

    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    private var isV2: Bool { V2Flags.isShellOn(stored: v2Stored) }

    var body: some View {
        screen.modifier(ProjectRestoreBanner(list: list, isOn: isV2))
    }

    // An identity per list, so opening another over this one never inherits its state.
    @ViewBuilder private var screen: some View {
        if list.isTripNode {
            TripRootView(rootID: list.treeRootID)
                .id(list.treeRootID)
        } else if list.isGroup {
            GroupPage(group: list, onOpen: onOpen)
                .id(list.id)
        } else if list.isProject && isV2 {
            ProjectDestination(project: list, onOpen: onOpen)
                .id(list.id)
        } else {
            ListDetailView(list: list)
                .id(list.id)
        }
    }
}

/// A project's page, unless a widget or a Control asked for something only the list does (add, shop, review).
private struct ProjectDestination: View {
    let project: ClearList
    let onOpen: (ClearList) -> Void
    @State private var asList: Bool

    init(project: ClearList, onOpen: @escaping (ClearList) -> Void) {
        self.project = project
        self.onOpen = onOpen
        let waiting = UserDefaults.standard.string(forKey: ListOpenAction.handedKey)
        _asList = State(initialValue: waiting?.hasPrefix(project.id.uuidString.lowercased()) == true)
    }

    var body: some View {
        if asList {
            ListDetailView(list: project)
        } else if project.projectKind == .mealPlan {
            MealPlanPage(plan: project, onOpen: onOpen)
        } else {
            ProjectPage(project: project, onOpen: onOpen)
        }
    }
}

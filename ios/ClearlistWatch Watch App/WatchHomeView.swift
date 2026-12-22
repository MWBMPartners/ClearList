//
//  WatchHomeView.swift
//  ClearlistWatch
//
//  Home (docs/widgets/DESIGN.md §8.1), in the app's style: "To Approve (n)" when there are ticks to approve, "My Chores
//  (n left)" when the person has chores, the featured list, "Next" (the next plan), then the other lists. Tapping a
//  list opens WatchListDetailView.
//

import SwiftUI

/// Where a row on Home, or a button in a list, goes.
enum WatchRoute: Hashable {
    case list(String)
    case shopping(String)
    case approvals
    case chores
    case settings
}

struct WatchHomeView: View {
    @EnvironmentObject var connectivity: WatchConnectivityManager
    @EnvironmentObject var standalone: WatchStandaloneController
    @State private var path = NavigationPath()

    private var look: WatchLook { WatchLook(styleRaw: connectivity.appStyleRaw) }

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if connectivity.lists.isEmpty && connectivity.cooking == nil {
                    emptyState
                } else {
                    listContent
                }
            }
            .navigationTitle("ClearList")
            .onChange(of: standalone.joinedListID) { _, id in
                // Join with a Code opened a list (W37).
                guard let id else { return }
                standalone.joinedListID = nil
                path = NavigationPath([WatchRoute.list(id)])
            }
            .navigationDestination(for: WatchRoute.self) { route in
                switch route {
                case .list(let id): WatchListDetailView(listID: id)
                case .shopping(let id): WatchShoppingView(listID: id)
                case .approvals: WatchApprovalsView()
                case .chores: WatchChoresView()
                case .settings: WatchSettingsView()
                }
            }
        }
        .alert("Couldn't Sync Changes", isPresented: .init(
            get: { connectivity.syncError != nil },
            set: { if !$0 { connectivity.syncError = nil } }
        )) { Button("OK", role: .cancel) {} }
        message: { Text(connectivity.syncError ?? "") }
    }

    // MARK: - List Content

    private var listContent: some View {
        let look = look
        let model = WatchHomeModel.make(lists: connectivity.lists, groceryID: connectivity.groceryListID,
                                        nowNext: connectivity.nowNext, now: .now)
        return List {
            if let cooking = connectivity.cooking {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if context.date < cooking.expiresAt { cookingRow(cooking, at: context.date, look: look) }
                }
            }
            if model.approvals > 0 {
                NavigationLink(value: WatchRoute.approvals) {
                    Label(WatchCopy.toApprove(model.approvals), systemImage: "checkmark.circle")
                        .font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text)
                }
                .watchRow(look)
            }
            if let left = model.choresLeft {
                NavigationLink(value: WatchRoute.chores) {
                    Label(WatchCopy.myChores(left: left), systemImage: "list.bullet.clipboard")
                        .font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text)
                }
                .watchRow(look)
            }
            if let featured = model.featured {
                NavigationLink(value: WatchRoute.list(featured.id)) {
                    WatchListRow(snapshot: featured, look: WatchLook(styleRaw: connectivity.appStyleRaw, listHex: featured.accentColorHex))
                }
                .watchRow(WatchLook(styleRaw: connectivity.appStyleRaw, listHex: featured.accentColorHex))
            }
            if let next = model.next {
                nextRow(next, look: look)
            }
            if !model.others.isEmpty {
                Section(look.label(WatchCopy.otherLists)) {
                    ForEach(model.others, id: \.id) { snap in
                        let rowLook = WatchLook(styleRaw: connectivity.appStyleRaw, listHex: snap.accentColorHex)
                        NavigationLink(value: WatchRoute.list(snap.id)) {
                            WatchListRow(snapshot: snap, look: rowLook)
                        }
                        .watchRow(rowLook)
                    }
                }
            }
            if standalone.isStandalone {
                NavigationLink(value: WatchRoute.settings) {
                    Label(WatchCopy.settings, systemImage: "gearshape").font(look.font(look.rowSize)).foregroundStyle(look.secondaryText)
                }
                .watchRow(look)
            }
        }
    }

    /// The cooking step in hand on the phone and its timer (ClearList V2 G9). Tapped on the phone. Words are OWNER REVIEW.
    private func cookingRow(_ cooking: CookingGlance, at now: Date, look: WatchLook) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(look.label("Cooking · \(cooking.position)")).font(look.font(11, weight: .semibold)).foregroundStyle(look.secondaryText)
            Text(cooking.text).font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text)
            if cooking.status == .running, let end = cooking.endsAt, end > now {
                Text(timerInterval: now...end, countsDown: true).font(look.countFont(20)).foregroundStyle(look.text)
            } else if cooking.status == .paused, let remaining = cooking.remaining {
                Text(CookingGlance.clock(remaining)).font(look.countFont(20)).foregroundStyle(look.text)
            }
            Text(cooking.statusText(at: now)).font(look.countFont(12)).foregroundStyle(look.secondaryText)
        }
        .watchRow(look)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("watch-cooking")
    }

    /// "Next": the next plan, its start and how long until then. Plans open on the phone.
    private func nextRow(_ next: NowNextEntry, look: WatchLook) -> some View {
        let phase = NowNextPhase(start: next.start, leaveBy: next.leaveBy, now: .now)
        return VStack(alignment: .leading, spacing: 2) {
            Text(look.label(WatchCopy.next)).font(look.font(11, weight: .semibold)).foregroundStyle(look.secondaryText)
            Text("\(next.tripEmoji) \(next.planName)").font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text).lineLimit(2)
            HStack(spacing: 4) {
                Text(next.startText)
                if let date = phase.countdownTo {
                    Text("· \(phase.words)\(Text(date, style: .timer))")
                } else {
                    Text("· \(phase.words)")
                }
            }
            .font(look.countFont(12)).foregroundStyle(look.secondaryText).lineLimit(1)
        }
        .watchRow(look)
        .accessibilityElement(children: .combine)
    }

    // MARK: - Empty State

    private var emptyState: some View {
        VStack(spacing: 12) {
            if standalone.isStandalone {
                NavigationLink(value: WatchRoute.settings) { Label(WatchCopy.settings, systemImage: "gearshape") }
            }
            Image(systemName: "iphone.and.arrow.forward")
                .font(.system(size: 32))
                .foregroundStyle(.secondary)
            Text(WatchCopy.emptyHome)
                .font(.footnote)
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
        }
    }
}

// MARK: - List Row

struct WatchListRow: View {
    let snapshot: WidgetListSnapshot
    let look: WatchLook

    private var uncheckedCount: Int { ListWidgetModel.left(snapshot) }

    var body: some View {
        HStack(spacing: 8) {
            Text(snapshot.emoji)
                .font(.title3)

            VStack(alignment: .leading, spacing: 2) {
                Text(snapshot.name)
                    .font(look.font(look.rowSize, weight: .semibold))
                    .foregroundStyle(look.text)
                    .lineLimit(2)
                Text(WatchCopy.left(uncheckedCount))
                    .font(look.countFont(12))
                    .foregroundStyle(look.secondaryText)
            }
        }
    }
}

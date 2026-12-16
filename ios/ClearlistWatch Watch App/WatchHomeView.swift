//
//  WatchHomeView.swift
//  ClearlistWatch
//
//  Displays the user's lists. Grocery list pinned at top.
//  Tapping a list navigates to WatchListDetailView for check-off.
//

import SwiftUI

struct WatchHomeView: View {
    @EnvironmentObject var connectivity: WatchConnectivityManager

    var body: some View {
        NavigationStack {
            Group {
                if connectivity.lists.isEmpty {
                    emptyState
                } else {
                    listContent
                }
            }
            .navigationTitle("ClearList")
            .navigationDestination(for: String.self) { listID in
                WatchListDetailView(listID: listID)
            }
        }
        .alert("Couldn’t Sync Changes", isPresented: .init(
            get: { connectivity.syncError != nil },
            set: { if !$0 { connectivity.syncError = nil } }
        )) { Button("OK", role: .cancel) {} }
        message: { Text(connectivity.syncError ?? "") }
    }

    // MARK: - List Content

    private var listContent: some View {
        List {
            // Grocery list featured at top
            if let grocery = connectivity.groceryList {
                Section {
                    NavigationLink(value: grocery.id) {
                        WatchListRow(snapshot: grocery)
                    }
                }
            }

            // Other lists
            let others = connectivity.lists.filter {
                $0.id != connectivity.groceryList?.id
            }
            if !others.isEmpty {
                Section("Other Lists") {
                    ForEach(others, id: \.id) { snap in
                        NavigationLink(value: snap.id) {
                            WatchListRow(snapshot: snap)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Empty State

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "iphone.and.arrow.forward")
                .font(.system(size: 32))
                .foregroundStyle(.secondary)
            Text("Open ClearList on\nyour iPhone to sync")
                .font(.footnote)
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
        }
    }
}

// MARK: - List Row

struct WatchListRow: View {
    let snapshot: WidgetListSnapshot

    private var uncheckedCount: Int {
        snapshot.items.filter { !$0.isChecked }.count
    }

    var body: some View {
        HStack(spacing: 8) {
            Text(snapshot.emoji)
                .font(.title3)

            VStack(alignment: .leading, spacing: 2) {
                Text(snapshot.name)
                    .font(.headline)
                    .lineLimit(2)
                Text("\(uncheckedCount) remaining")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

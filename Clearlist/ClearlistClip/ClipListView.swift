//
//  ClipListView.swift
//  ClearlistClip
//
//  Shows a shared list in the App Clip — read-only item list with a prominent
//  "Get Clearlist" button to install the full app.
//
//  Data comes from the App Group shared store (if installed alongside the main app)
//  or from a URL-encoded snapshot embedded in the incoming URL query parameters.
//

import SwiftUI

// MARK: - Root

struct ClipRootView: View {
    @Binding var listID: String?

    var body: some View {
        if let id = listID, let snapshot = resolveList(id: id) {
            ClipListView(snapshot: snapshot)
        } else {
            ClipLoadingView(listID: listID)
        }
    }

    private func resolveList(id: String) -> WidgetListSnapshot? {
        AppGroupService.readWidgetData().first { $0.id == id }
    }
}

// MARK: - List View

struct ClipListView: View {
    let snapshot: WidgetListSnapshot

    private var accentColor: Color { clipAccent(snapshot.accentColorHex) }
    private var unchecked: [WidgetItemSnapshot] { snapshot.items.filter { !$0.isChecked } }
    private var checked:   [WidgetItemSnapshot] { snapshot.items.filter {  $0.isChecked } }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    // Progress card
                    progressCard
                        .padding(.horizontal, 16)
                        .padding(.top, 16)
                        .padding(.bottom, 12)

                    // Items
                    if !unchecked.isEmpty {
                        itemSection(title: "To Get", items: unchecked)
                    }
                    if !checked.isEmpty {
                        itemSection(title: "Done (\(checked.count))", items: checked)
                    }

                    // Download CTA
                    downloadCard
                        .padding(.horizontal, 16)
                        .padding(.top, 20)
                        .padding(.bottom, 32)
                }
            }
            .navigationTitle("\(snapshot.emoji) \(snapshot.name)")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        }
    }

    // MARK: Progress Card

    private var progressCard: some View {
        HStack(spacing: 16) {
            ZStack {
                Circle().stroke(accentColor.opacity(0.18), lineWidth: 5)
                Circle()
                    .trim(from: 0, to: CGFloat(snapshot.progress))
                    .stroke(accentColor, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                VStack(spacing: 0) {
                    Text("\(snapshot.checkedCount)")
                        .font(.system(size: 20, weight: .bold, design: .rounded))
                    Text("/ \(snapshot.totalCount)")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
            .frame(width: 60, height: 60)

            VStack(alignment: .leading, spacing: 4) {
                Text(snapshot.name)
                    .font(.headline)
                Text(progressLabel)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer()
        }
        .padding(16)
        .background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private var progressLabel: String {
        let remaining = snapshot.totalCount - snapshot.checkedCount
        if remaining == 0 { return "All done!" }
        return "\(remaining) item\(remaining == 1 ? "" : "s") remaining"
    }

    // MARK: Item Section

    private func itemSection(title: String, items: [WidgetItemSnapshot]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title)
                .font(.system(size: 13, weight: .semibold))
                .textCase(.uppercase)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 16)
                .padding(.top, 20)
                .padding(.bottom, 8)

            VStack(spacing: 0) {
                ForEach(items) { item in
                    clipItemRow(item: item)
                    if item.id != items.last?.id {
                        Divider().padding(.leading, 52)
                    }
                }
            }
            .background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .padding(.horizontal, 16)
        }
    }

    private func clipItemRow(item: WidgetItemSnapshot) -> some View {
        HStack(spacing: 12) {
            Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                .font(.system(size: 20))
                .foregroundStyle(item.isChecked ? .green : accentColor.opacity(0.5))

            Text(item.emoji).font(.system(size: 16))

            VStack(alignment: .leading, spacing: 1) {
                Text(item.name)
                    .font(.system(size: 14, weight: .medium))
                    .strikethrough(item.isChecked)
                    .foregroundStyle(item.isChecked ? .secondary : .primary)
                if !item.quantityText.isEmpty {
                    Text(item.quantityText)
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    // MARK: Download CTA

    private var downloadCard: some View {
        VStack(spacing: 14) {
            Text("Want to manage your own lists?")
                .font(.system(size: 15, weight: .semibold))
                .multilineTextAlignment(.center)

            Text("Clearlist lets you build smart shopping lists, scan receipts, track spending, and shop together.")
                .font(.system(size: 13))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            Link(destination: URL(string: "https://apps.apple.com/app/clearlist/id000000000")!) {
                Label("Get Clearlist — Free", systemImage: "arrow.down.circle.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(accentColor, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
        }
        .padding(18)
        .background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}

// MARK: - Loading / Not Found View

struct ClipLoadingView: View {
    let listID: String?

    var body: some View {
        VStack(spacing: 20) {
            if listID == nil {
                Image(systemName: "link.badge.plus")
                    .font(.system(size: 48))
                    .foregroundStyle(.secondary)
                Text("Open a shared Clearlist link to view a list here.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            } else {
                ProgressView()
                Text("Loading list…")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }

            Link(destination: URL(string: "https://apps.apple.com/app/clearlist/id000000000")!) {
                Label("Get Clearlist", systemImage: "arrow.down.circle.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
            }
            .buttonStyle(.borderedProminent)
        }
        .padding(32)
    }
}

// MARK: - Helpers

/// Self-contained hex→Color for the Clip target (no import of UtilitiesExtensions needed).
private func clipAccent(_ hex: String) -> Color {
    let h = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
    var int: UInt64 = 0
    Scanner(string: h).scanHexInt64(&int)
    let r, g, b: UInt64
    switch h.count {
    case 3:  (r, g, b) = ((int >> 8) * 17, (int >> 4 & 0xF) * 17, (int & 0xF) * 17)
    case 6:  (r, g, b) = (int >> 16, int >> 8 & 0xFF, int & 0xFF)
    default: (r, g, b) = (0, 122, 255)
    }
    return Color(.sRGB, red: Double(r) / 255, green: Double(g) / 255, blue: Double(b) / 255)
}

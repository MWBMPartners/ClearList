//
//  UtilitiesCrossOut.swift
//  Clearlist
//
//  Crossing out (holiday plan M2): the Settings ▸ Lists ▸ "Cross Out With"
//  choice, and the list row's double-tap gate. The model rules are on
//  `ListItem` (`isCrossedOut`, `setCrossedOut`, `toggleCrossedOut`).
//

import Foundation

/// How a list row crosses an item out (Settings ▸ Lists ▸ "Cross Out With").
/// A local preference, not synced, like the other settings. Android:
/// `CrossOutGesture` / `AppSetting.CROSS_OUT_GESTURE`, same key and raw values.
enum CrossOutGesture: String, CaseIterable, Identifiable {
    case doubleTap, longPress

    /// The UserDefaults key, holding the raw value ("doubleTap" by default). The
    /// Settings and list screens declare the same literal in their AppStorage, as
    /// every other setting does (Android's `IosSettingsSourcesTest` reads them).
    static let defaultsKey = "clearlist.crossOutGesture"

    var id: String { rawValue }
    var label: String { self == .doubleTap ? "Double Tap" : "Long-Press Menu" }

    /// Unknown or empty values read as Double Tap.
    static func from(_ raw: String) -> CrossOutGesture { CrossOutGesture(rawValue: raw) ?? .doubleTap }
}

/// Double Tap mode: a row's first tap waits `window`; a second tap on the same row
/// inside it crosses out instead of opening. A tap on another row replaces the wait.
/// The window is Android's double-tap timeout (`combinedClickable`, 300 ms).
@MainActor final class RowTapGate {
    static let window: TimeInterval = 0.3
    private var pending: (id: UUID, at: Date, task: Task<Void, Never>)?

    /// Whether a tap on `id` at `now` is the second of a double tap.
    static func isSecondTap(on id: UUID, after previous: (id: UUID, at: Date)?, at now: Date) -> Bool {
        guard let previous else { return false }
        return previous.id == id && now.timeIntervalSince(previous.at) < window
    }

    /// `single` runs once the window passes without a second tap; `double` runs at once on one.
    func tap(_ id: UUID, now: Date = Date(), single: @escaping @MainActor () -> Void, double: () -> Void) {
        if Self.isSecondTap(on: id, after: pending.map { ($0.id, $0.at) }, at: now) {
            cancel(); double(); return
        }
        cancel()
        let task = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            self?.pending = nil
            single()
        }
        pending = (id, now, task)
    }

    /// Drops a waiting single tap (the screen went away, or the row was reused).
    func cancel() { pending?.task.cancel(); pending = nil }
}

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
/// inside it crosses out instead of opening. A tap on another row fires the waiting
/// single tap at once (it opens that row), then starts its own wait.
/// The window is Android's double-tap timeout (`combinedClickable`, 300 ms).
@MainActor final class RowTapGate {
    nonisolated static let window: TimeInterval = 0.3
    /// UI tests only (`-clearlist.uiTestTapWindow <seconds>`): XCUITest can't land two taps in 300 ms
    /// (its double tap is one touch, which a Button fires once), so the test widens the window.
    static var configuredWindow: TimeInterval {
        #if DEBUG
        let override = UserDefaults.standard.double(forKey: "clearlist.uiTestTapWindow")
        if override > 0 { return override }
        #endif
        return window
    }
    private let windowLength = RowTapGate.configuredWindow
    private var pending: (id: UUID, at: Date, task: Task<Void, Never>, single: @MainActor () -> Void)?

    /// Whether a tap on `id` at `now` is the second of a double tap.
    static func isSecondTap(on id: UUID, after previous: (id: UUID, at: Date)?, at now: Date,
                            window: TimeInterval = RowTapGate.window) -> Bool {
        guard let previous else { return false }
        return previous.id == id && now.timeIntervalSince(previous.at) < window
    }

    /// `single` runs once the window passes without a second tap; `double` runs at once on one.
    func tap(_ id: UUID, now: Date = Date(), single: @escaping @MainActor () -> Void, double: () -> Void) {
        if Self.isSecondTap(on: id, after: pending.map { ($0.id, $0.at) }, at: now, window: windowLength) {
            cancel(); double(); return
        }
        flush()
        let wait = windowLength
        let task = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(wait))
            guard !Task.isCancelled else { return }
            self?.pending = nil
            single()
        }
        pending = (id, now, task, single)
    }

    /// Fires the waiting single tap now (a tap landed on another row).
    private func flush() {
        guard let waiting = pending else { return }
        cancel()
        waiting.single()
    }

    /// Drops a waiting single tap (the screen went away, or the row was reused).
    func cancel() { pending?.task.cancel(); pending = nil }

    /// The waiting single tap's task, so tests can await it instead of sleeping past the window.
    var pendingTask: Task<Void, Never>? { pending?.task }
}

/// How faded a crossed-out item draws (design D11). Android also fades to 0.45, but ships 0.7 under high-contrast text.
enum RowFade {
    static let crossedOut = 0.45
    static let crossedOutHighContrast = 0.7
    static func opacity(isCrossedOut: Bool, highContrast: Bool) -> Double {
        guard isCrossedOut else { return 1 }
        return highContrast ? crossedOutHighContrast : crossedOut
    }
    /// What `ItemRow` reads for its name, emoji and photo icon.
    static func opacity(for item: ListItem, highContrast: Bool) -> Double {
        opacity(isCrossedOut: item.isCrossedOut, highContrast: highContrast)
    }
}

/// Which default (activate) action a list row gets, as a pure function of the
/// Cross Out setting and the row's state. Double Tap mode defers the row's tap,
/// so VoiceOver / Voice Control / Switch Control get an activate that opens at
/// once; every other row keeps the Button's own activation.
nonisolated enum RowActivation: Equatable {
    /// The Button's own activation (an accessibilityAction(.default) would replace it).
    case buttonDefault
    /// Double Tap mode: the tap waits, so assistive activation opens the item directly.
    case opensDirectly

    /// Collected rows, viewers and edit mode stay instant (design §5.1).
    static func usesDoubleTap(gesture: CrossOutGesture, isChecked: Bool, isViewer: Bool, isEditing: Bool) -> Bool {
        gesture == .doubleTap && !isViewer && !isChecked && !isEditing
    }

    static func forRow(gesture: CrossOutGesture, isChecked: Bool, isViewer: Bool, isEditing: Bool) -> RowActivation {
        usesDoubleTap(gesture: gesture, isChecked: isChecked, isViewer: isViewer, isEditing: isEditing)
            ? .opensDirectly : .buttonDefault
    }
}

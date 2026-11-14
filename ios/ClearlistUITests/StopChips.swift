import XCTest

/// A stop screen shows one view at a time (F1 §1): the Ideas, one day, or All. These reach a view through the strip's
/// chips, so a test that reads a day's header, the ideas or the continuous agenda starts by choosing it.
extension XCUIApplication {
    @MainActor
    private func stopChip(_ id: String) -> XCUIElement { descendants(matching: .any)[id].firstMatch }

    /// Taps a chip, first sliding the strip sideways when the chip is off screen (the largest text sizes).
    @MainActor
    private func tapStopChip(_ id: String) {
        let chip = stopChip(id)
        _ = chip.waitForExistence(timeout: 10)
        let strip = descendants(matching: .any)["day-strip"].firstMatch
        for _ in 0..<8 where !chip.isHittable && strip.exists { strip.swipeLeft() }
        chip.tap()
    }

    /// Shows one day (its header is the proof).
    @MainActor
    func showStopDay(_ day: String) {
        if descendants(matching: .any)["day-header-\(day)"].firstMatch.exists, !stopChip("day-chip-all").isSelected { return }
        tapStopChip("day-chip-\(day)")
        _ = descendants(matching: .any)["day-header-\(day)"].firstMatch.waitForExistence(timeout: 10)
    }

    /// Shows only the Ideas.
    @MainActor
    func showStopIdeas() {
        tapStopChip("day-chip-ideas")
        _ = stopChip("stop-ideas").waitForExistence(timeout: 10)
    }

    /// Shows the continuous agenda.
    @MainActor
    func showStopAll() {
        tapStopChip("day-chip-all")
        _ = stopChip("stop-ideas").waitForExistence(timeout: 10)
    }
}

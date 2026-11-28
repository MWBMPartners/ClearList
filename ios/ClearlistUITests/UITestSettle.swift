import XCTest

/// Waiting for an element to stop moving before it is touched. A sheet or menu animates in (slowly under machine
/// load), and a coordinate worked out while it is still moving lands on empty space.
extension XCUIApplication {
    /// True when the element exists, is enabled, has a non-empty frame that is unchanged across a short settle,
    /// and lies inside the app window.
    @MainActor
    func isSettledInView(_ target: XCUIElement, settle: TimeInterval = 0.3) -> Bool {
        guard target.exists else { return false }
        let before = target.frame
        RunLoop.current.run(until: Date().addingTimeInterval(settle))
        guard target.exists, target.isEnabled else { return false }
        let after = target.frame
        return !after.isEmpty && after == before && windows.firstMatch.frame.contains(after)
    }

    /// Polls `isSettledInView` until it holds or `timeout` passes; returns whether it did.
    @MainActor
    func waitUntilSettledInView(_ target: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if isSettledInView(target) { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        } while Date() < deadline
        return isSettledInView(target)
    }
}

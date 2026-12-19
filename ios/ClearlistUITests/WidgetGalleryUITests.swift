import XCTest

/// The widgets in every style, light and dark (docs/widgets/DESIGN.md §11.1, P2-I11): `-ClearlistGallery widgets` draws each
/// widget at each family's point size over sample values, and this attaches a screenshot of every widget's section for
/// a person to look at. Nothing compares the images (W43). It needs a simulator.
final class WidgetGalleryUITests: XCTestCase {
    private let styles = ["native", "ledger", "tint", "soft", "compact"]
    private let widgets = ["list", "today", "group", "chores", "inbox", "activities"]
    /// One tile per widget that must be on screen, by identifier, to know the section drew.
    private let tiles = ["list": "widget-gallery-list-small", "today": "widget-gallery-today-small", "group": "widget-gallery-group-small",
                         "chores": "widget-gallery-chores-approve-small", "inbox": "widget-gallery-inbox-small",
                         "activities": "widget-gallery-activities-shopping"]

    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // One test per style: ten launches and sixty sections in one test outgrew the per-test time allowance once the Live
    // Activities section was added (about 350 s against 300 s). Each style still draws every widget, light and dark.
    @MainActor func testEveryWidgetDrawsInNativeLightAndDark() { drawEveryWidget(in: "native") }
    @MainActor func testEveryWidgetDrawsInLedgerLightAndDark() { drawEveryWidget(in: "ledger") }
    @MainActor func testEveryWidgetDrawsInTintLightAndDark() { drawEveryWidget(in: "tint") }
    @MainActor func testEveryWidgetDrawsInSoftLightAndDark() { drawEveryWidget(in: "soft") }
    @MainActor func testEveryWidgetDrawsInCompactLightAndDark() { drawEveryWidget(in: "compact") }

    /// Each style in `styles` has its own test above: this keeps the list and the tests from drifting apart.
    func testEveryStyleHasATest() {
        XCTAssertEqual(styles, ["native", "ledger", "tint", "soft", "compact"])
    }

    @MainActor
    private func drawEveryWidget(in style: String) {
        for scheme in ["light", "dark"] {
            let app = XCUIApplication()
            app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                                   "-ClearlistStyle", style, "-clearlist.colorScheme", scheme, "-ClearlistGallery", "widgets"]
            app.launch()
            let gallery = app.descendants(matching: .any)["widget-gallery"].firstMatch
            XCTAssertTrue(gallery.waitForExistence(timeout: 30), "\(style) \(scheme): the widget gallery opens")
            for widget in widgets {
                let header = app.descendants(matching: .any)["widget-gallery-\(widget)"].firstMatch
                XCTAssertTrue(header.waitForExistence(timeout: 10), "\(style) \(scheme): \(widget) has a section")
                bringIntoView(header, in: app)
                let tile = app.descendants(matching: .any)[tiles[widget]!].firstMatch
                XCTAssertTrue(tile.exists, "\(style) \(scheme): \(widget) draws its first tile")
                capture("\(widget) in \(style) \(scheme)", app: app)
            }
            app.terminate()
        }
    }

    /// Scrolls until `element` is on screen (at most 12 swipes, up then down).
    @MainActor
    private func bringIntoView(_ element: XCUIElement, in app: XCUIApplication) {
        let screen = app.windows.firstMatch.frame
        func visible() -> Bool { element.isHittable && screen.contains(CGPoint(x: element.frame.midX, y: element.frame.midY)) }
        var swipes = 0
        while !visible() && swipes < 12 { app.swipeUp(); swipes += 1 }
        swipes = 0
        while !visible() && swipes < 24 { app.swipeDown(); swipes += 1 }
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}

import Foundation
import Testing
@testable import Clearlist

// The Safari extension's native side (S2-08): message parsing and the outbox write. The extension target
// itself is build-only (B5); the handler is a thin wrapper over `InboxSafariCapture`, tested here.
struct SafariHandlerTests {
    private func box() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("safari-box-\(UUID().uuidString)"))
    }

    private func message(url: Any? = "https://example.com/a", title: Any? = "A page", selection: Any? = nil, type: String = "save_page") -> [String: Any] {
        var body: [String: Any] = ["type": type]
        if let url { body["url"] = url }
        if let title { body["title"] = title }
        if let selection { body["selection"] = selection }
        return body
    }

    private func capture(_ outbox: InboxOutbox?, on: Bool = true, scope: String? = "alice") -> InboxSafariCapture {
        InboxSafariCapture(outbox: outbox, scope: { scope }, smartFilingEnabled: { on })
    }

    @Test func parsesAPage() {
        let page = InboxSafariPage(message: message(selection: "  quoted text  "))
        #expect(page?.url == "https://example.com/a")
        #expect(page?.title == "A page")
        #expect(page?.selection == "quoted text")
    }

    @Test func rejectsUnusableURLs() {
        for bad in ["javascript:alert(1)", "file:///etc/passwd", "ftp://x.com", "about:blank", "not a url", "", "   ",
                    "https://", "https://exa mple.com", "https://example.com/" + String(repeating: "a", count: 2100)] {
            #expect(InboxSafariPage(message: message(url: bad)) == nil, "\(bad.prefix(30))")
        }
        #expect(InboxSafariPage(message: message(url: nil)) == nil)
        #expect(InboxSafariPage(message: message(url: 42)) == nil)
    }

    @Test func boundsTitleAndSelection() {
        let page = InboxSafariPage(message: message(title: String(repeating: "t", count: 1000), selection: String(repeating: "s", count: 50_000)))
        #expect(page?.title?.count == InboxSafariPage.maxTitleLength)
        #expect(page?.selection?.count == InboxSafariPage.maxSelectionCharacters)
        let empty = InboxSafariPage(message: message(title: "  ", selection: "\n"))
        #expect(empty?.title == nil)
        #expect(empty?.selection == nil)
        #expect(InboxSafariPage(message: message(title: 7, selection: ["x"]))?.title == nil)
    }

    // S2-18 (P1-L2): the server counts code points, so the title is cut by Unicode scalars, keeping whole characters.
    // 300 flags were 600 code points and the whole capture came back 400.
    @Test func titlesAreCutByScalarsAsTheServerCountsThem() {
        let flags = String(repeating: "🇬🇧", count: 300)
        let page = InboxSafariPage(message: message(title: flags))
        #expect(page?.title?.unicodeScalars.count == InboxSafariPage.maxTitleLength)
        #expect(page?.title == String(repeating: "🇬🇧", count: InboxSafariPage.maxTitleLength / 2))
        let marks = String(repeating: "e" + String(repeating: "\u{0301}", count: 20), count: 300)
        #expect((InboxLimits.clip(marks, scalars: 500).unicodeScalars.count) <= 500)
        #expect(InboxLimits.clip(marks, scalars: 500).count == 500 / 21)
        #expect(InboxLimits.clip("plain", scalars: 500) == "plain")
    }

    @Test func unknownMessageIsIgnored() throws {
        let outbox = box()
        let capture = capture(outbox)
        #expect(capture.handle(message: message(type: "something_else")) == nil)
        #expect(capture.handle(message: "save_page") == nil)
        #expect(capture.handle(message: nil) == nil)
        #expect(capture.handle(message: ["url": "https://example.com"]) == nil)
        #expect(try outbox.items(scope: "alice").isEmpty)
    }

    @Test func savesTheLinkAndSelectionOnTheSafariChannel() throws {
        let outbox = box()
        let result = capture(outbox).handle(message: message(selection: "a quote"))
        #expect(result?.outcome == .saved)
        #expect(result?.saved == 2)
        #expect(result?.message.hasPrefix("Saved on device") == true)
        let items = try outbox.items(scope: "alice")
        #expect(items.count == 2)
        #expect(items.allSatisfy { $0.channel == "ios_safari" && $0.status == .localPending })
        #expect(items.filter { $0.kind == .url }.first?.url == "https://example.com/a")
        #expect(items.filter { $0.kind == .url }.first?.title == "A page")
        #expect(Set(items.map(\.captureID)).count == 1)
    }

    @Test func linkOnlyWhenNoSelection() throws {
        let outbox = box()
        #expect(capture(outbox).handle(message: message())?.saved == 1)
        #expect(try outbox.items(scope: "alice").count == 1)
    }

    @Test func smartFilingOffSavesNothingAndSaysSo() throws {
        let outbox = box()
        let result = capture(outbox, on: false).handle(message: message())
        #expect(result?.outcome == .smartFilingOff)
        #expect(result?.message == InboxSafariCapture.smartFilingOffMessage)
        #expect(try outbox.items(scope: "alice").isEmpty)
    }

    // S2-22 (P1-L16): guest mode (sign-in skipped) has no account to send to, so nothing is kept on the device.
    @Test func guestModeSavesNothingAndSaysToSignIn() throws {
        let outbox = box()
        defer { try? FileManager.default.removeItem(at: outbox.directory) }
        let result = try #require(capture(outbox, scope: "guest").handle(message: message(selection: "some text")))
        #expect(result.outcome == .signInRequired && result.saved == 0)
        #expect(result.message == "Sign in to ClearList to use Smart Inbox. Nothing was saved.")
        #expect(try outbox.items(scope: "guest").isEmpty)
        // The outbox itself refuses too, whatever calls it.
        #expect(throws: InboxOutboxError.signInRequired) { try outbox.enqueueURL("https://example.com/", scope: "guest", captureID: UUID()) }
        #expect(throws: InboxOutboxError.signInRequired) { try outbox.enqueueText("text", scope: "guest", captureID: UUID()) }
    }

    @Test func noAccountOrNoStorageSavesNothing() {
        #expect(capture(box(), scope: nil).handle(message: message())?.outcome == .unavailable)
        #expect(capture(nil).handle(message: message())?.outcome == .unavailable)
        #expect(capture(box()).handle(message: message(url: "javascript:1"))?.outcome == .invalid)
    }

    @Test func replyCarriesOneHonestLine() {
        let reply = InboxSafariResult(outcome: .saved, saved: 1).reply
        #expect(reply["status"] as? String == "saved")
        #expect((reply["message"] as? String)?.contains("received") == false)
    }
}

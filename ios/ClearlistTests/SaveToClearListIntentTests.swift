import Foundation
import Testing
import UniformTypeIdentifiers
@testable import Clearlist

struct SaveToClearListIntentTests {
    private func outbox() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("intent-outbox-\(UUID().uuidString)"))
    }

    private func capture(_ box: InboxOutbox, on: Bool = true, scope: String? = "alice") -> InboxIntentCapture {
        InboxIntentCapture(outbox: box, scope: { scope }, smartFilingEnabled: { on })
    }

    private func tempFile(_ name: String, _ bytes: Data) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString)-\(name)")
        try bytes.write(to: url)
        return url
    }

    @Test func channelIsTheContractsShortcutChannel() {
        #expect(InboxIntentCapture.channel == "ios_shortcut")
    }

    @Test func textLinkAndFileEachEnqueueWithTheShortcutChannel() throws {
        let box = outbox()
        let file = try tempFile("booking.pdf", Data("%PDF-1.4 x".utf8))
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: file) }
        let result = capture(box).save([
            .text("Table for two at 8pm"), .link(URL(string: "https://example.com/recipe")!),
            .file(file, name: "booking.pdf", type: .pdf),
        ])
        #expect(result.savedCount == 3)
        // A PDF is held until the app has read its text on the phone, so it is not yet pending upload.
        #expect(try box.pendingUpload(scope: "alice").count == 2)
        #expect(try box.heldItems(scope: "alice").count == 1)
        let items = try box.items(scope: "alice")
        #expect(items.count == 3)
        #expect(items.allSatisfy { $0.channel == "ios_shortcut" && $0.status == .localPending })
        #expect(Set(items.map(\.kind)).count == 3)
        #expect(items.first { $0.mimeType == "application/pdf" } != nil)
        #expect(Set(items.map(\.captureID)).count == 1)
    }

    @Test func multipleItemsShareOneCaptureAndDuplicatesCollapse() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let result = capture(box).save([.text("one"), .text("two"), .text("one"), .text("https://example.com/a")])
        #expect(result.savedCount == 3)
        #expect(try box.pendingUpload(scope: "alice").filter { $0.kind == .url }.count == 1)
    }

    @Test func smartFilingOffSavesNothingAndSaysSo() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let result = capture(box, on: false).save([.text("keep me")])
        #expect(result.smartFilingOff && result.savedCount == 0)
        #expect(result.message == InboxIntentCapture.smartFilingOffMessage)
        #expect(result.message.contains("Settings"))
        #expect(try box.pendingUpload(scope: "alice").isEmpty)
    }

    @Test func guestModeSavesNothingAndSaysToSignIn() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let result = capture(box, scope: "guest").save([.text("x"), .link(URL(string: "https://example.com/")!)])
        #expect(result.signInRequired && result.savedCount == 0)
        #expect(result.message == "Sign in to ClearList to use Smart Inbox. Nothing was saved.")
        #expect(try box.items(scope: "guest").isEmpty)
    }

    @Test func noAccountOrStorageSavesNothingWithoutCrashing() {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        #expect(capture(box, scope: nil).save([.text("x")]).unavailable)
        #expect(InboxIntentCapture(outbox: nil, scope: { "a" }, smartFilingEnabled: { true }).save([.text("x")]).unavailable)
    }

    @Test func unsupportedAndOversizedAreCountedNotDropped() throws {
        let box = outbox()
        let video = try tempFile("clip.mov", Data("x".utf8))
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: video) }
        let result = capture(box).save([.file(video, name: "clip.mov", type: .movie), .text("   ")])
        #expect(result.savedCount == 0 && result.unsupported == 2)
        #expect(result.message.contains("Nothing saved"))
    }

    @Test func resultTextIsHonestAboutDeviceOnlyState() {
        var one = InboxIntentResult(); one.saved = [UUID()]
        var two = InboxIntentResult(); two.saved = [UUID(), UUID()]; two.unsupported = 1
        #expect(one.message.hasPrefix("Saved on device."))
        #expect(two.message.hasPrefix("Saved 2 items on device."))
        #expect(two.message.contains("1 not saved"))
        for result in [one, two, InboxIntentResult()] {
            let lower = result.message.lowercased()
            for claim in ["received", "uploaded", "filed", "delivered", "sent to"] { #expect(!lower.contains(claim)) }
        }
    }

    @Test func savingNeverMarksAnythingConfirmed() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        _ = capture(box).save([.text("a"), .link(URL(string: "https://example.com")!)])
        let items = try box.items(scope: "alice")
        #expect(items.allSatisfy { $0.status == .localPending && $0.importID == nil && $0.attempts == 0 })
    }
}

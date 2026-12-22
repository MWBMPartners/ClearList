import Foundation
import PDFKit
import Testing
import UIKit
import UniformTypeIdentifiers
import Vision
@testable import Clearlist

struct InboxOCRTests {
    private func temp(_ ext: String) -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("ocr-\(UUID().uuidString).\(ext)")
    }

    private func outbox() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("ocr-outbox-\(UUID().uuidString)"))
    }

    private static let sample = "Booking confirmation\nHotel Alba Madrid\nCheck in 14 March 2027\nReference ABC123XYZ"

    /// A white PNG with the sample text rendered large and dark.
    private func renderedImage() throws -> URL {
        let size = CGSize(width: 1400, height: 700)
        let image = UIGraphicsImageRenderer(size: size).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            (Self.sample as NSString).draw(in: CGRect(x: 40, y: 40, width: 1320, height: 620), withAttributes: [
                .font: UIFont.systemFont(ofSize: 80, weight: .semibold), .foregroundColor: UIColor.black,
            ])
        }
        let url = temp("png")
        try #require(image.pngData()).write(to: url)
        return url
    }

    private func generatedPDF() throws -> URL {
        let url = temp("pdf")
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 612, height: 792))
        try renderer.writePDF(to: url) { context in
            context.beginPage()
            (Self.sample as NSString).draw(in: CGRect(x: 40, y: 40, width: 532, height: 700),
                                           withAttributes: [.font: UIFont.systemFont(ofSize: 24)])
            context.beginPage()
            ("Second page total 42.50 EUR" as NSString).draw(at: CGPoint(x: 40, y: 40),
                                                             withAttributes: [.font: UIFont.systemFont(ofSize: 24)])
        }
        return url
    }

    /// A PDF whose pages are only pictures of `words` (no text layer), as a scanner makes: each page is a rendered image.
    private func scannedPDF(words: [String]) throws -> URL {
        let url = temp("pdf")
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 612, height: 792))
        try renderer.writePDF(to: url) { context in
            for word in words {
                context.beginPage()
                let size = CGSize(width: 1224, height: 1584)
                let picture = UIGraphicsImageRenderer(size: size).image { image in
                    UIColor.white.setFill()
                    image.fill(CGRect(origin: .zero, size: size))
                    ("Scanned page\n\(word)" as NSString).draw(in: CGRect(x: 80, y: 120, width: 1060, height: 600), withAttributes: [
                        .font: UIFont.systemFont(ofSize: 110, weight: .semibold), .foregroundColor: UIColor.black,
                    ])
                }
                picture.draw(in: CGRect(x: 0, y: 0, width: 612, height: 792))
            }
        }
        return url
    }

    @Test func aScannedPDFWithNoTextLayerIsReadWithVision() async throws {
        let url = try scannedPDF(words: ["Alpha"])
        defer { try? FileManager.default.removeItem(at: url) }
        #expect(InboxOCR.readPDF(url).text == nil, "the generated PDF has no text layer")
        let result = await InboxOCR.read(url, mime: "application/pdf")
        let text = try #require(result.text)
        #expect(text.localizedCaseInsensitiveContains("Alpha"))
        #expect(result.pages == 1)
    }

    @Test func aScannedPDFIsReadOnlyToItsFirstFivePages() async throws {
        let url = try scannedPDF(words: ["Alpha", "Bravo", "Charlie", "Delta", "Echo", "Foxtrot", "Golf"])
        defer { try? FileManager.default.removeItem(at: url) }
        let result = await InboxOCR.read(url, mime: "application/pdf")
        let text = try #require(result.text)
        #expect(InboxOCR.maxScannedPDFPages == 5)
        #expect(text.localizedCaseInsensitiveContains("Alpha") && text.localizedCaseInsensitiveContains("Echo"))
        #expect(!text.localizedCaseInsensitiveContains("Foxtrot") && !text.localizedCaseInsensitiveContains("Golf"))
        #expect(result.pages == 7)
        #expect(InboxTextSidecar.fits(text))
    }

    @Test func aTextLayerStillWinsOverTheScanFallbackAndACancelledReadGivesNothing() async throws {
        let layered = try generatedPDF()
        let scanned = try scannedPDF(words: ["Alpha"])
        defer { try? FileManager.default.removeItem(at: layered); try? FileManager.default.removeItem(at: scanned) }
        let fromLayer = await InboxOCR.readPDFWithScanFallback(layered)
        #expect(fromLayer == InboxOCR.readPDF(layered), "a PDF with a text layer is never rendered")
        let cancelled = await Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return await InboxOCR.recognizeScannedPDF(scanned)
        }.value
        #expect(cancelled == nil)
        let broken = temp("pdf")
        try Data("not a pdf".utf8).write(to: broken)
        defer { try? FileManager.default.removeItem(at: broken) }
        #expect(await InboxOCR.read(broken, mime: "application/pdf") == InboxOCRResult())
    }

    @Test func recognisesTextInARenderedImage() async throws {
        let url = try renderedImage()
        defer { try? FileManager.default.removeItem(at: url) }
        let result = await InboxOCR.read(url, mime: "image/png")
        let text = try #require(result.text)
        #expect(text.localizedCaseInsensitiveContains("ABC123XYZ"))
        #expect(text.localizedCaseInsensitiveContains("Madrid"))
    }

    /// Two cards side by side: V1's text is every line by its height, to the byte; read in blocks, one card and then the other.
    /// Their larger titles tell them from a table: plain lines that line up row by row are read as labels and values.
    @Test func blocksAreOnlyReadWhenAskedFor() async throws {
        let size = CGSize(width: 1800, height: 700)
        let cards = ["Pottery evening\nThe Old Kiln\nBring an apron", "Rowing taster\nWest Boathouse\nWear soft shoes"]
        let image = UIGraphicsImageRenderer(size: size).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            for (i, card) in cards.enumerated() {
                let text = NSMutableAttributedString(string: card, attributes: [.font: UIFont.systemFont(ofSize: 60), .foregroundColor: UIColor.black])
                let title = (card as NSString).range(of: card.components(separatedBy: "\n")[0])
                text.addAttribute(.font, value: UIFont.systemFont(ofSize: 96, weight: .bold), range: title)
                text.draw(in: CGRect(x: 60 + i * 950, y: 80, width: 800, height: 560))
            }
        }
        let url = temp("png")
        try #require(image.pngData()).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        request.automaticallyDetectsLanguage = true
        try VNImageRequestHandler(url: url).perform([request])
        let v1 = InboxTextSidecar.bounded(InboxOCR.lines(from: request.results ?? []))
        #expect(await InboxOCR.read(url, mime: "image/png").text == v1)
        #expect(InboxOCR.recognizeForExtension(imageAt: url) == v1)
        let inBlocks = await InboxOCR.read(url, mime: "image/png", blocks: true).text
        #expect(inBlocks == cards.joined(separator: "\n\n"))
    }

    @Test func readingInBlocksIsOffUntilTheServerSaysSo() {
        let was = InboxOCR.inBlocks
        defer { InboxOCR.inBlocks = was }
        UserDefaults(suiteName: AppGroup.identifier)?.removeObject(forKey: InboxOCR.blocksKey)
        #expect(!InboxOCR.inBlocks)
        InboxOCR.inBlocks = true
        #expect(InboxOCR.inBlocks)
    }

    @Test func extractsTextFromAGeneratedPDF() async throws {
        let url = try generatedPDF()
        defer { try? FileManager.default.removeItem(at: url) }
        let result = await InboxOCR.read(url, mime: "application/pdf")
        let text = try #require(result.text)
        #expect(text.contains("ABC123XYZ"))
        #expect(text.contains("42.50"))
        #expect(result.pages == 2)
    }

    @Test func nonImageOrPDFHasNoSidecarAndGarbageFailsQuietly() async throws {
        let notes = temp("txt")
        try Data("hello there".utf8).write(to: notes)
        let broken = temp("png")
        try Data("not an image".utf8).write(to: broken)
        defer { try? FileManager.default.removeItem(at: notes); try? FileManager.default.removeItem(at: broken) }
        #expect(await InboxOCR.read(notes, mime: "text/plain") == InboxOCRResult())
        #expect(await InboxOCR.read(broken, mime: "image/png").text == nil)
    }

    @Test func sidecarIsBoundedToTheContractLimits() {
        let long = String(repeating: "Total 12.50 EUR for the order\n", count: 5_000)
        let cut = InboxTextSidecar.bounded(long)
        #expect(cut != nil)
        #expect(cut!.unicodeScalars.count <= InboxTextSidecar.maxCharacters)
        #expect(InboxTextSidecar.fits(cut!))
        // Multi-byte text is cut by encoded size too.
        let wide = InboxTextSidecar.bounded(String(repeating: "合計金額 ", count: 20_000))
        #expect(wide != nil && InboxTextSidecar.fits(wide!))
        // Blank and noise give nothing.
        #expect(InboxTextSidecar.bounded("  \n\n  ") == nil)
        #expect(InboxTextSidecar.bounded("- . ,") == nil)
        // Blank-line runs collapse.
        #expect(InboxTextSidecar.bounded("Alpha beta gamma\n\n\n\n\nDelta epsilon")! == "Alpha beta gamma\n\nDelta epsilon")
    }

    @Test func enqueueStoresTheSidecarAndTheEnvelopeCarriesIt() throws {
        let box = outbox()
        let source = temp("pdf")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        try Data("%PDF-1.4 fake".utf8).write(to: source)
        let item = try box.enqueueFile(copying: source, name: "Booking.pdf", mimeType: "application/pdf", scope: "alice",
                                       captureID: UUID(), channel: "ios_app", sidecar: "Hotel Alba ABC123XYZ", pages: 3)
        #expect(item.channel == "ios_app" && item.pages == 3)
        #expect(box.sidecarText(for: item) == "Hotel Alba ABC123XYZ")
        let plans = InboxEnvelopeBuilder.plans(for: [item], outbox: box, deviceID: UUID())
        let envelopeItem = try #require(plans.first?.envelope.items.first)
        #expect(envelopeItem.text == "Hotel Alba ABC123XYZ")
        #expect(envelopeItem.pages == 3)
        #expect(plans.first?.envelope.channel == "ios_app")
        // Removing the item removes its sidecar.
        try box.remove(id: item.id, scope: "alice")
        #expect(box.sidecarText(for: item) == nil)
        // Without a sidecar the item has no text.
        let plain = try box.enqueueFile(copying: source, mimeType: "application/pdf", scope: "alice", captureID: UUID())
        let plan = InboxEnvelopeBuilder.plans(for: [plain], outbox: box, deviceID: UUID())
        #expect(plan.first?.envelope.items.first?.text == nil)
    }

    @Test func appCaptureEnqueuesWithTheReadersTextAndFallsBackWithoutIt() async throws {
        let box = outbox()
        let one = temp("png"), two = temp("png")
        defer { [one, two].forEach { try? FileManager.default.removeItem(at: $0) }; try? FileManager.default.removeItem(at: box.directory) }
        try Data([0x89, 0x50, 0x4E, 0x47, 1, 2, 3]).write(to: one)
        try Data([0x89, 0x50, 0x4E, 0x47, 4, 5, 6]).write(to: two)
        let capture = InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { true },
                                      reader: { url, _ in url == one ? InboxOCRResult(text: "Receipt Tesco 12.50") : InboxOCRResult() })
        let result = await capture.save([.file(one, name: "a.png", type: .png), .file(two, name: "b.png", type: .png),
                                         .text("ignored")])
        #expect(result.savedCount == 2 && result.unsupported == 1)
        #expect(result.message.hasPrefix("Saved 2 items on device."))
        let items = try box.pendingUpload(scope: "alice")
        #expect(items.allSatisfy { $0.channel == "ios_app" && Set($0.captureID.uuidString).count > 1 })
        #expect(Set(items.map(\.captureID)).count == 1)
        let texts = items.map { box.sidecarText(for: $0) }
        #expect(texts.contains("Receipt Tesco 12.50") && texts.contains(nil))
    }

    // S2-22 (P1-L6): the size is checked before the text is read, the temporary copies never outlive a capture, and a sweep
    // at launch removes what an earlier run left.
    @Test func aFileOverTheLimitIsTurnedAwayBeforeItIsRead() async throws {
        let box = outbox()
        let big = temp("pdf"), small = temp("png")
        defer { [big, small].forEach { try? FileManager.default.removeItem(at: $0) }; try? FileManager.default.removeItem(at: box.directory) }
        FileManager.default.createFile(atPath: big.path, contents: nil)
        let handle = try FileHandle(forWritingTo: big)
        try handle.truncate(atOffset: UInt64(InboxOutbox.maxFileBytes) + 1)
        try handle.close()
        try Data([0x89, 0x50, 0x4E, 0x47, 1]).write(to: small)
        let reads = ReadLog()
        let capture = InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { true }, reader: { url, _ in reads.add(url); return InboxOCRResult() })
        let result = await capture.save([.file(big, name: "big.pdf", type: .pdf), .file(small, name: "small.png", type: .png)])
        #expect(result.tooLarge == 1 && result.savedCount == 1)
        #expect(reads.urls == [small], "the oversized file was never read")
    }

    @MainActor
    @Test func aCaptureRefusedWhileAnotherRunsRemovesItsCopiesAtOnce() async throws {
        let model = InboxCaptureModel()
        let box = outbox()
        model.capture = { InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { false }) }
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let first = temp("jpg"), second = temp("jpg")
        defer { try? FileManager.default.removeItem(at: first); try? FileManager.default.removeItem(at: second) }
        try Data([1]).write(to: first)
        try Data([2]).write(to: second)
        model.save([], cleanup: [first])
        #expect(model.isSaving)
        model.save([.file(second, name: "b.jpg", type: .jpeg)], cleanup: [second])   // refused: busy
        #expect(!FileManager.default.fileExists(atPath: second.path))
        for _ in 0..<200 where model.isSaving { await Task.yield() }
        #expect(!FileManager.default.fileExists(atPath: first.path), "and the running capture removes its own")
    }

    @MainActor
    @Test func theCaptureStaysBusyWhileThePickersFilesAreCopied() throws {
        let model = InboxCaptureModel()
        #expect(model.beginLoading())
        #expect(!model.beginLoading(), "a second Add meanwhile is refused before anything is copied")
        #expect(model.isSaving)
    }

    @Test func theLaunchSweepRemovesLeftoverCapturesAndOnlyThose() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-sweep-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        for name in ["inbox-photo-1.jpg", "inbox-scan-2.jpg", "other.txt"] { try Data([1]).write(to: directory.appendingPathComponent(name)) }
        InboxCaptureTemp.sweep(in: directory)
        #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path) == ["other.txt"])
    }

    @Test func guestModeSavesNothingFromTheInAppCapture() async throws {
        let box = outbox()
        let file = temp("png")
        defer { try? FileManager.default.removeItem(at: file); try? FileManager.default.removeItem(at: box.directory) }
        try Data([0x89, 0x50, 0x4E, 0x47, 1]).write(to: file)
        let reads = ReadLog()
        let capture = InboxAppCapture(outbox: box, scope: { "guest" }, smartFilingEnabled: { true }, reader: { url, _ in reads.add(url); return InboxOCRResult() })
        let result = await capture.save([.file(file, name: "a.png", type: .png)])
        #expect(result.signInRequired && result.savedCount == 0 && reads.urls.isEmpty)
        #expect(try box.items(scope: "guest").isEmpty)
    }

    @Test func smartFilingOffSavesNothing() async throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let capture = InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { false })
        let result = await capture.save([.file(URL(fileURLWithPath: "/nonexistent.png"), name: nil, type: .png)])
        #expect(result.smartFilingOff && result.savedCount == 0)
        #expect(try box.pendingUpload(scope: "alice").isEmpty)
    }

    @Test func cameraRequestIsConsumedOnce() throws {
        let suite = "InboxOCRTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        #expect(InboxCaptureRequest.consumeCamera(defaults) == false)
        defaults.set(InboxIntentRequest.cameraValue, forKey: InboxIntentRequest.captureKey)
        #expect(InboxCaptureRequest.consumeCamera(defaults) == true)
        #expect(defaults.string(forKey: InboxIntentRequest.captureKey) == nil)
        #expect(InboxCaptureRequest.consumeCamera(defaults) == false)
        // An unknown value is cleared and opens nothing.
        defaults.set("other", forKey: InboxIntentRequest.captureKey)
        #expect(InboxCaptureRequest.consumeCamera(defaults) == false)
        #expect(defaults.string(forKey: InboxIntentRequest.captureKey) == nil)
    }
}

/// The files a reader was asked about.
private final class ReadLog: @unchecked Sendable {
    private let lock = NSLock()
    private var seen: [URL] = []
    func add(_ url: URL) { lock.lock(); seen.append(url); lock.unlock() }
    var urls: [URL] { lock.lock(); defer { lock.unlock() }; return seen }
}

// DV-03: files saved by the share extension and the intents.
struct InboxShareSidecarTests {
    private func temp(_ ext: String) -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("shs-\(UUID().uuidString).\(ext)")
    }

    private func outbox() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("shs-outbox-\(UUID().uuidString)"))
    }

    private let longText = "Booking confirmation for Hotel Alba Madrid. Check in 14 March 2027, check out 16 March 2027. Reference ABC123XYZ."

    @Test func planRoutesPDFsAndImages() {
        let layer = InboxPDFTextLayer.Reading(text: longText, pages: 2)
        #expect(InboxShareSidecar.plan(mime: "application/pdf", layer: layer) == .init(text: longText, pages: 2, hold: false))
        // A scan: held for the app's OCR, pages kept.
        #expect(InboxShareSidecar.plan(mime: "application/pdf", layer: .init(text: nil, pages: 3)) == .init(text: nil, pages: 3, hold: true))
        #expect(InboxShareSidecar.plan(mime: "image/jpeg", layer: nil) == .init(text: nil, pages: nil, hold: true))
        #expect(InboxShareSidecar.plan(mime: "text/plain", layer: nil) == .init(text: nil, pages: nil, hold: false))
    }

    @Test func aPDFWithATextLayerGetsASidecarFromThePlanAndTheEnvelopeCarriesIt() throws {
        let url = temp("pdf")
        try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 612, height: 792)).writePDF(to: url) { context in
            context.beginPage()
            (longText as NSString).draw(in: CGRect(x: 40, y: 40, width: 532, height: 700), withAttributes: [.font: UIFont.systemFont(ofSize: 20)])
        }
        defer { try? FileManager.default.removeItem(at: url) }
        let plan = InboxShareSidecar.plan(for: url, mime: "application/pdf")
        #expect(!plan.hold && plan.pages == 1)
        let text = try #require(plan.text)
        #expect(text.contains("ABC123XYZ") && InboxTextSidecar.fits(text))
        let box = outbox()
        let saved = try box.enqueueFile(copying: url, mimeType: "application/pdf", scope: "alice", captureID: UUID(),
                                        channel: "ios_share", sidecar: plan.text, pages: plan.pages, holdForText: plan.hold)
        let plans = InboxEnvelopeBuilder.plans(for: try box.pendingUpload(scope: "alice"), outbox: box, deviceID: UUID())
        #expect(plans.flatMap(\.itemIDs) == [saved.id])
        let item = try #require(plans.first?.envelope.items.first)
        #expect(item.text?.contains("ABC123XYZ") == true && item.pages == 1)
    }

    @Test func aHeldFileIsNotSentUntilTheAppAttachesItsText() throws {
        let url = temp("png")
        try Data([0x89, 0x50, 0x4E, 0x47, 1, 2, 3]).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let box = outbox()
        let saved = try box.enqueueFile(copying: url, mimeType: "application/octet-stream", scope: "alice", captureID: UUID(),
                                        channel: "ios_share", holdForText: true)
        #expect(box.isHeld(saved.id))
        #expect(try box.pendingUpload(scope: "alice").isEmpty)
        #expect(try box.heldItems(scope: "alice").map(\.id) == [saved.id])
        try box.attachSidecar(longText, pages: nil, to: saved.id, scope: "alice")
        #expect(!box.isHeld(saved.id))
        #expect(try box.pendingUpload(scope: "alice").map(\.id) == [saved.id])
        #expect(box.sidecarText(for: saved) == longText)
        // Nothing readable: released with no text, so the file goes as it is.
        let other = try box.enqueueFile(copying: url, mimeType: "application/octet-stream", scope: "alice", captureID: UUID(), holdForText: true)
        try box.attachSidecar(nil, pages: nil, to: other.id, scope: "alice")
        #expect(box.sidecarText(for: other) == nil && !box.isHeld(other.id))
        #expect(try box.pendingUpload(scope: "alice").count == 2)
    }
}

// DV-03 follow-up: when the share extension reads a photo itself, and when it holds it.
struct InboxReadPolicyTests {
    private let url = URL(fileURLWithPath: "/tmp/x.jpg")
    private let enough = InboxReadPolicy.minHeadroomBytes

    @Test func headroomDecidesWhetherToRead() {
        #expect(InboxReadPolicy.minHeadroomBytes == 60 * 1024 * 1024)
        #expect(InboxReadPolicy.shouldRead(headroom: enough))
        #expect(!InboxReadPolicy.shouldRead(headroom: enough - 1))
        #expect(!InboxReadPolicy.shouldRead(headroom: 0))
        #expect(!InboxReadPolicy.shouldRead(headroom: nil))
    }

    @Test func theTimeBudgetAndAnEmptyReadingHold() {
        #expect(InboxReadPolicy.budget == 4)
        #expect(InboxReadPolicy.canSend(text: "Hotel Alba", elapsed: 3.9))
        #expect(InboxReadPolicy.canSend(text: "Hotel Alba", elapsed: 4))
        #expect(!InboxReadPolicy.canSend(text: "Hotel Alba", elapsed: 4.1))
        #expect(!InboxReadPolicy.canSend(text: nil, elapsed: 0.1))
        #expect(!InboxReadPolicy.canSend(text: "", elapsed: 0.1))
    }

    @Test func aPhotoIsReadWhenThereIsRoomAndHeldOtherwise() {
        var reads = 0
        let ok = InboxShareSidecar.plan(for: url, mime: "image/jpeg", headroom: { enough }, imageReader: { _ in reads += 1; return "Receipt Tesco 12.50" })
        #expect(ok == .init(text: "Receipt Tesco 12.50", pages: nil, hold: false) && reads == 1)
        let low = InboxShareSidecar.plan(for: url, mime: "image/jpeg", headroom: { enough - 1 }, imageReader: { _ in reads += 1; return "x" })
        #expect(low.hold && low.text == nil && reads == 1, "no headroom: Vision is not even started")
        let unknown = InboxShareSidecar.plan(for: url, mime: "image/png", headroom: { nil }, imageReader: { _ in reads += 1; return "x" })
        #expect(unknown.hold && reads == 1)
        let nothing = InboxShareSidecar.plan(for: url, mime: "image/png", headroom: { enough }, imageReader: { _ in nil })
        #expect(nothing.hold && nothing.text == nil)
        var clock = Date(timeIntervalSince1970: 0)
        let slow = InboxShareSidecar.plan(for: url, mime: "image/png", headroom: { enough },
                                          imageReader: { _ in clock = clock.addingTimeInterval(5); return "late" }, now: { clock })
        #expect(slow.hold && slow.text == nil, "over the 4 s budget: held, not sent")
    }

    @Test func theRefreshComesSoonWhileAFileWaits() {
        #expect(InboxReadPolicy.refreshInterval(hasHeldItems: true) == 15 * 60)
        #expect(InboxReadPolicy.refreshInterval(hasHeldItems: false) == 4 * 60 * 60)
    }
}

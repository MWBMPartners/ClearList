//
//  ServicesInboxOCR.swift
//  Clearlist
//
//  The device's own text for a PDF or an image (S2-07, plan decision 11): PDFKit's text layer for PDFs,
//  Vision `VNRecognizeTextRequest` (accurate, language-corrected) for images and scans. The result goes
//  to the server as the file item's `text` sidecar (CONTRACT.md: at most 50,000 characters), so the server
//  can skip the image path. Any failure, timeout or cancellation yields nil and the file goes without a sidecar.
//  A scanned PDF with no text layer falls back to OCR: its first `maxScannedPDFPages` pages are rendered with PDFKit
//  (S2-20) and read with the same Vision request, under the same timeout, cancellation and text bounds.
//
//  Bounds: the work runs off the main thread, is cancellable, reads an image from its file (never decoded
//  by this code), reads at most `InboxPDFTextLayer.maxPages` pages one at a time, and stops as soon as the text is full.
//  Nothing is logged: no text, no names.
//

import Foundation
import ImageIO
import PDFKit
import Vision

nonisolated struct InboxOCRResult: Equatable, Sendable {
    var text: String?
    /// Pages in a PDF, when known.
    var pages: Int?
}

nonisolated enum InboxOCR {
    /// Pages of a PDF with no text layer rendered and read with Vision (S2-20), one at a time.
    static let maxScannedPDFPages = 5
    /// The longest side, in pixels, of a rendered scanned page: enough for Vision's accurate level, bounded in memory.
    static let scannedPageLongestSide: CGFloat = 2_000
    /// The whole read of one file gives up after this long.
    static let timeout: TimeInterval = 20
    /// Amounts are read a second time (`AmountSigns`) only this early in that, so a slow phone never loses the text over it.
    static let signsWithin: TimeInterval = 6

    /// Whether a capture's text is read in blocks: only while the server reads any kind of capture for this person (API_CONTRACT
    /// §19.4 `universal`). Kept in the App Group, since the share extension reads photos too. Off, the text is V1's to the byte.
    static var inBlocks: Bool {
        get { AppGroup.defaults?.bool(forKey: blocksKey) ?? false }
        set { AppGroup.defaults?.set(newValue, forKey: blocksKey) }
    }
    static let blocksKey = "clearlist.inbox.universal"

    /// The sidecar for the file at `url`, or an empty result. Never throws; honours cancellation.
    /// `codes` (V2): the QR and bar codes on an image are added to its text, as text: nothing is ever opened.
    /// `blocks` (V2): what stands together on the page stays together (`TextBlocks`), instead of every line by its height.
    static func read(_ url: URL, mime: String, timeout: TimeInterval = InboxOCR.timeout, codes: Bool = false, blocks: Bool = false) async -> InboxOCRResult {
        guard mime == "application/pdf" || mime.hasPrefix("image/") else { return InboxOCRResult() }
        let signsBy = Date().addingTimeInterval(min(signsWithin, timeout / 3))
        return await withTaskGroup(of: InboxOCRResult?.self) { group in
            group.addTask {
                if mime == "application/pdf" { return await Self.readPDFWithScanFallback(url, blocks: blocks, signsBy: signsBy) }
                let text = await Self.recognize(imageAt: url, blocks: blocks, signsBy: signsBy)
                return InboxOCRResult(text: codes ? Self.adding(codes: Self.codes(imageAt: url), to: text) : text)
            }
            group.addTask {
                try? await Task.sleep(for: .seconds(timeout))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first ?? InboxOCRResult()
        }
    }

    // MARK: PDF

    /// The text layer, else (a scan with no layer) the first pages read with Vision. Honours cancellation between pages.
    static func readPDFWithScanFallback(_ url: URL, blocks: Bool = false, signsBy: Date = .distantPast) async -> InboxOCRResult {
        let layer = readPDF(url)
        guard layer.text == nil, layer.pages != nil, !Task.isCancelled else { return layer }
        guard let scanned = await recognizeScannedPDF(url, blocks: blocks, signsBy: signsBy) else { return layer }
        return InboxOCRResult(text: scanned, pages: layer.pages)
    }

    /// Renders up to `maxScannedPDFPages` pages with PDFKit, one at a time, and reads each with Vision; the text of the
    /// pages in order, bounded as any sidecar, or nil when nothing useful was read (or the work was cancelled).
    static func recognizeScannedPDF(_ url: URL, blocks: Bool = false, signsBy: Date = .distantPast) async -> String? {
        guard let document = PDFDocument(url: url) else { return nil }
        var collected = ""
        var scalars = 0
        for index in 0..<min(document.pageCount, maxScannedPDFPages) {
            if Task.isCancelled { return nil }
            guard let image = renderedPage(document.page(at: index)) else { continue }
            if let chunk = await recognize(cgImage: image, blocks: blocks, signsBy: signsBy), !chunk.isEmpty {
                collected += chunk + "\n"
                scalars += chunk.unicodeScalars.count
            }
            if scalars > InboxTextSidecar.maxCharacters { break }
        }
        return Task.isCancelled ? nil : InboxTextSidecar.bounded(collected)
    }

    /// One page as a white-backed bitmap whose longest side is `scannedPageLongestSide` pixels.
    static func renderedPage(_ page: PDFPage?) -> CGImage? {
        autoreleasepool {
            guard let page else { return nil }
            let box = page.bounds(for: .mediaBox)
            let longest = max(box.width, box.height)
            guard longest > 0 else { return nil }
            let scale = scannedPageLongestSide / longest
            let size = CGSize(width: (box.width * scale).rounded(), height: (box.height * scale).rounded())
            return page.thumbnail(of: size, for: .mediaBox).cgImage
        }
    }

    /// PDFKit's text layer (shared with the share extension). A scan with no layer gives no text here (see `readPDFWithScanFallback`).
    static func readPDF(_ url: URL) -> InboxOCRResult {
        let layer = InboxPDFTextLayer.read(url)
        return InboxOCRResult(text: layer.text, pages: layer.pages)
    }

    // MARK: Codes

    /// At most this many codes, of at most this many characters each, are kept.
    static let maxCodes = 5
    static let maxCodeLength = 2_048

    /// The payloads of the QR and bar codes in the image, read on the device.
    static func codes(imageAt url: URL) -> [String] {
        let request = VNDetectBarcodesRequest()
        guard (try? VNImageRequestHandler(url: url, options: [:]).perform([request])) != nil else { return [] }
        return (request.results ?? []).compactMap(\.payloadStringValue)
    }

    /// The text with a "Code:" line for each code worth keeping. A sign-in secret is never kept: a one-time password's
    /// code is left out, and a Wi-Fi code loses its password; a web address is cleaned as every captured link is.
    static func adding(codes: [String], to text: String?) -> String? {
        var seen: Set<String> = []
        let lines = codes.compactMap { code -> String? in
            var code = code.trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = code.lowercased()
            if code.isEmpty || lower.hasPrefix("otpauth") { return nil }
            if lower.hasPrefix("wifi:") {
                code = code.replacingOccurrences(of: #"(?i)([:;])P:(\\.|[^;\\])*;"#, with: "$1", options: .regularExpression)
            } else if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
                code = InboxURLSanitizer.clean(code)
            }
            code = String(code.prefix(maxCodeLength))
            return seen.insert(code).inserted ? "Code: \(code)" : nil
        }.prefix(maxCodes)
        guard !lines.isEmpty else { return text }
        return InboxTextSidecar.bounded((lines + [text ?? ""]).joined(separator: "\n"))
    }

    // MARK: Images

    /// An upright copy of at most `longestSide` px, made with ImageIO: the full image is never decoded.
    static func copy(ofImageAt url: URL, longestSide: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: longestSide,
        ] as CFDictionary)
    }

    /// For the share extension and App Intents (DV-03): one photo, read on the calling thread. A copy of at most
    /// `InboxReadPolicy.longestSide` px is made with ImageIO (the full image is never decoded), then Vision reads it, accurate.
    /// Nil when the copy can't be made, nothing is read, or `budget` runs out (the request is cancelled).
    static func recognizeForExtension(imageAt url: URL, budget: TimeInterval = InboxReadPolicy.budget, blocks: Bool = false) -> String? {
        let deadline = Date().addingTimeInterval(budget)
        return autoreleasepool { () -> String? in
            guard let image = copy(ofImageAt: url, longestSide: InboxReadPolicy.longestSide) else { return nil }
            guard Date() < deadline else { return nil }
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.usesLanguageCorrection = true
            request.automaticallyDetectsLanguage = true
            let done = DispatchSemaphore(value: 0)
            nonisolated(unsafe) var succeeded = false
            let box = OCRRequestBox(request: request)
            DispatchQueue.global(qos: .userInitiated).async {
                autoreleasepool { succeeded = (try? VNImageRequestHandler(cgImage: image, options: [:]).perform([box.request])) != nil }
                done.signal()
            }
            if done.wait(timeout: .now() + max(0.1, deadline.timeIntervalSinceNow)) == .timedOut {
                request.cancel()
                return nil
            }
            guard succeeded else { return nil }
            return InboxTextSidecar.bounded(text(from: request.results ?? [], size: blocks ? CGSize(width: image.width, height: image.height) : nil))
        }
    }

    /// Vision text recognition, accurate and language-corrected, from the image's own file (Vision reads it itself).
    static func recognize(imageAt url: URL, blocks: Bool = false, signsBy: Date = .distantPast) async -> String? {
        await recognize(size: blocks ? size(ofImageAt: url) : nil, signsBy: signsBy) { VNImageRequestHandler(url: url, options: [:]) }
    }

    /// The same request over a bitmap held in memory (a rendered page of a scanned PDF).
    static func recognize(cgImage: CGImage, blocks: Bool = false, signsBy: Date = .distantPast) async -> String? {
        await recognize(size: blocks ? CGSize(width: cgImage.width, height: cgImage.height) : nil, signsBy: signsBy) { VNImageRequestHandler(cgImage: cgImage, options: [:]) }
    }

    /// `signsBy`: until when the amounts in a text read in blocks may be read a second time.
    private static func recognize(size: CGSize?, signsBy: Date, _ makeHandler: () -> VNImageRequestHandler) async -> String? {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        request.automaticallyDetectsLanguage = true
        let others = AmountSigns.languages.map { language in
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.usesLanguageCorrection = false
            request.recognitionLanguages = [language]
            return request
        }
        return await withTaskCancellationHandler {
            { () -> String? in
                if Task.isCancelled { return nil }
                let handler = makeHandler()
                do { try handler.perform([request]) } catch { return nil }
                if Task.isCancelled { return nil }
                guard let size else { return InboxTextSidecar.bounded(lines(from: request.results ?? [])) }
                var pieces = pieces(from: request.results ?? [], size: size)
                if AmountSigns.isNeeded(pieces), Date() < signsBy, (try? handler.perform(others)) != nil {
                    pieces = AmountSigns.settled(pieces, by: others.map { Self.pieces(from: $0.results ?? [], size: size) })
                }
                if Task.isCancelled { return nil }
                return InboxTextSidecar.bounded(TextBlocks.text(pieces))
            }()
        } onCancel: {
            ([request] + others).forEach { $0.cancel() }
        }
    }

    /// With the picture's `size` (V2) in blocks, else V1's order.
    private static func text(from observations: [VNRecognizedTextObservation], size: CGSize?) -> String {
        guard let size else { return lines(from: observations) }
        return TextBlocks.text(pieces(from: observations, size: size))
    }

    /// Vision gives shares of the picture from its bottom left; `TextBlocks` takes pixels from the top left.
    static func pieces(from observations: [VNRecognizedTextObservation], size: CGSize) -> [TextPiece] {
        observations.compactMap { o in
            guard let text = o.topCandidates(1).first?.string else { return nil }
            return TextPiece(text: text, corners: [o.topLeft, o.topRight, o.bottomRight, o.bottomLeft].flatMap { [Double($0.x * size.width), Double((1 - $0.y) * size.height)] })
        }
    }

    /// An image file's size as it is shown, from its header.
    static func size(ofImageAt url: URL) -> CGSize? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let header = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = header[kCGImagePropertyPixelWidth] as? Double, let height = header[kCGImagePropertyPixelHeight] as? Double else { return nil }
        let turned = (header[kCGImagePropertyOrientation] as? UInt32 ?? 1) > 4
        return turned ? CGSize(width: height, height: width) : CGSize(width: width, height: height)
    }

    /// V1's reading order: top to bottom, then left to right for lines at the same height.
    static func lines(from observations: [VNRecognizedTextObservation]) -> String {
        let sorted = observations.sorted { a, b in
            if abs(a.boundingBox.midY - b.boundingBox.midY) > 0.01 { return a.boundingBox.midY > b.boundingBox.midY }
            return a.boundingBox.minX < b.boundingBox.minX
        }
        return sorted.compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
    }
}

/// Carries a text request to the worker queue. The request isn't Sendable, but Vision lets another thread `cancel()`
/// a running request, and nothing else reads it until the semaphore says the work is done.
private nonisolated struct OCRRequestBox: @unchecked Sendable {
    let request: VNRecognizeTextRequest
}

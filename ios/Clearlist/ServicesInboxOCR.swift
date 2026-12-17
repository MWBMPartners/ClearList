//
//  ServicesInboxOCR.swift
//  Clearlist
//
//  The device's own text for a PDF or an image (S2-07, plan decision 11): PDFKit's text layer for PDFs,
//  Vision `VNRecognizeTextRequest` (accurate, language-corrected) for images and scans. The result goes
//  to the server as the file item's `text` sidecar (CONTRACT.md: at most 50,000 characters), so the server
//  can skip the image path. Any failure, timeout or cancellation yields nil and the file goes without a sidecar.
//
//  Bounds: the work runs off the main thread, is cancellable, reads an image from its file (never decoded
//  by this code), reads at most `maxPDFPages` pages one at a time, and stops as soon as the text is full.
//  Nothing is logged: no text, no names.
//

import Foundation
import PDFKit
import Vision

nonisolated struct InboxOCRResult: Equatable, Sendable {
    var text: String?
    /// Pages in a PDF, when known.
    var pages: Int?
}

nonisolated enum InboxOCR {
    /// PDF pages read for text, one at a time.
    static let maxPDFPages = 40
    /// The whole read of one file gives up after this long.
    static let timeout: TimeInterval = 20

    /// The sidecar for the file at `url`, or an empty result. Never throws; honours cancellation.
    static func read(_ url: URL, mime: String, timeout: TimeInterval = InboxOCR.timeout) async -> InboxOCRResult {
        guard mime == "application/pdf" || mime.hasPrefix("image/") else { return InboxOCRResult() }
        return await withTaskGroup(of: InboxOCRResult?.self) { group in
            group.addTask {
                mime == "application/pdf" ? Self.readPDF(url) : InboxOCRResult(text: await Self.recognize(imageAt: url))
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

    /// PDFKit's text layer. A scan with no layer gives no text (the file still goes, and the server reads it).
    static func readPDF(_ url: URL) -> InboxOCRResult {
        // Runs in the caller's child task (off the main thread, see `read`), so cancellation reaches the loop.
        guard let document = PDFDocument(url: url) else { return InboxOCRResult() }
        let pages = document.pageCount
        var collected = ""
        var scalars = 0
        for index in 0..<min(pages, maxPDFPages) {
            if Task.isCancelled { return InboxOCRResult(pages: pages) }
            let chunk: String? = autoreleasepool { document.page(at: index)?.string }
            if let chunk, !chunk.isEmpty {
                collected += chunk + "\n"
                scalars += chunk.unicodeScalars.count
            }
            // Past the cap there is no use reading on.
            if scalars > InboxTextSidecar.maxCharacters { break }
        }
        return InboxOCRResult(text: InboxTextSidecar.bounded(collected), pages: pages > 0 ? pages : nil)
    }

    // MARK: Images

    /// Vision text recognition, accurate and language-corrected, from the image's own file (Vision reads it itself).
    static func recognize(imageAt url: URL) async -> String? {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        request.automaticallyDetectsLanguage = true
        return await withTaskCancellationHandler {
            { () -> String? in
                if Task.isCancelled { return nil }
                let handler = VNImageRequestHandler(url: url, options: [:])
                do { try handler.perform([request]) } catch { return nil }
                if Task.isCancelled { return nil }
                return InboxTextSidecar.bounded(lines(from: request.results ?? []))
            }()
        } onCancel: {
            request.cancel()
        }
    }

    /// Reading order: top to bottom, then left to right for lines at the same height.
    static func lines(from observations: [VNRecognizedTextObservation]) -> String {
        let sorted = observations.sorted { a, b in
            if abs(a.boundingBox.midY - b.boundingBox.midY) > 0.01 { return a.boundingBox.midY > b.boundingBox.midY }
            return a.boundingBox.minX < b.boundingBox.minX
        }
        return sorted.compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
    }
}

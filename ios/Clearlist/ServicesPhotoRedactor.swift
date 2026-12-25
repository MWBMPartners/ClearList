//
//  ServicesPhotoRedactor.swift
//  Clearlist
//
//  The Vision half of photo redaction (GDPR sweep DV-02; IMAGE_REDACTION.md §4.1 and §4.2). Reads the upright
//  upload bitmap with Vision (accurate, language correction off), builds the lines the plan call sends, maps each
//  planned run to a word-level box with `VNRecognizedText.boundingBox(for:)`, finds the barcodes, and paints a copy
//  of the bitmap (`RedactionPainter`). The decisions live in `ServicesPhotoRedactionLogic.swift`. A photo that can't
//  be read, planned, mapped or painted is never sent (`PhotoRedactionFailure`).
//

#if canImport(UIKit)
import Foundation
import UIKit
import Vision
import CoreText

extension UIImage {
    /// The bitmap a scan uploads, before the JPEG encode: upright, at most `maxDimension` on its longest side
    /// (the same sizing as `receiptUploadJPEG`), drawn at scale 1 so its pixels are the upload's pixels.
    nonisolated func redactionBitmap(maxDimension: CGFloat = 2000) -> CGImage? {
        var target = size
        let longest = max(size.width, size.height)
        if longest > maxDimension {
            let scale = maxDimension / longest
            target = CGSize(width: max(1, (size.width * scale).rounded()), height: max(1, (size.height * scale).rounded()))
        }
        guard target.width >= 1, target.height >= 1 else { return nil }
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: target, format: format).image { _ in
            self.draw(in: CGRect(origin: .zero, size: target))
        }.cgImage
    }
}

/// A photo that has been read: its bitmap, the lines to plan, and what is needed to paint a plan on a copy.
nonisolated final class PreparedPhoto: @unchecked Sendable {
    let lines: [String]
    private let bitmap: CGImage
    private let fragments: [OcrFragment]
    private let candidates: [VNRecognizedText?]
    private let layout: [OcrLayoutLine]
    private let barcodes: [RedactQuad]

    private init(bitmap: CGImage, fragments: [OcrFragment], candidates: [VNRecognizedText?], layout: [OcrLayoutLine],
                 barcodes: [RedactQuad]) {
        self.bitmap = bitmap
        self.fragments = fragments
        self.candidates = candidates
        self.layout = layout
        self.lines = layout.map(\.text)
        self.barcodes = barcodes
    }

    /// Reads `image` as it will be uploaded. Throws `.noText` when OCR finds none and `.paintFailed` when the
    /// bitmap or the barcode pass fails.
    static func read(_ image: UIImage) async throws -> PreparedPhoto {
        try await Task.detached(priority: .userInitiated) { () throws -> PreparedPhoto in
            guard let bitmap = image.redactionBitmap() else { throw PhotoRedactionFailure.paintFailed }
            let width = CGFloat(bitmap.width), height = CGFloat(bitmap.height)
            func pixel(_ p: CGPoint) -> CGPoint { CGPoint(x: p.x * width, y: (1 - p.y) * height) }
            func quad(_ o: VNRectangleObservation) -> RedactQuad {
                RedactQuad(topLeft: pixel(o.topLeft), topRight: pixel(o.topRight),
                           bottomRight: pixel(o.bottomRight), bottomLeft: pixel(o.bottomLeft))
            }

            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            // The restored booking reference comes from this text: correction can rewrite a code.
            request.usesLanguageCorrection = false
            request.automaticallyDetectsLanguage = true
            let handler = VNImageRequestHandler(cgImage: bitmap, orientation: .up, options: [:])
            guard (try? handler.perform([request])) != nil else { throw PhotoRedactionFailure.noText }

            var fragments: [OcrFragment] = []
            var candidates: [VNRecognizedText?] = []
            for observation in request.results ?? [] {
                let candidate = observation.topCandidates(1).first
                fragments.append(OcrFragment(text: candidate?.string ?? "", confidence: candidate?.confidence ?? 0, quad: quad(observation)))
                candidates.append(candidate)
            }
            let layout = OcrLayout.lines(fragments)
            guard !layout.isEmpty else { throw PhotoRedactionFailure.noText }

            // Every barcode and 2D code: a boarding pass's holds the name and the booking reference.
            let codes = VNDetectBarcodesRequest()
            guard (try? handler.perform([codes])) != nil else { throw PhotoRedactionFailure.paintFailed }
            let barcodes = (codes.results ?? []).map(quad)
            return PreparedPhoto(bitmap: bitmap, fragments: fragments, candidates: candidates, layout: layout, barcodes: barcodes)
        }.value
    }

    /// The upload for `plan`: every run and every barcode painted on a copy of the bitmap, encoded with the
    /// existing upload encoder. Throws `.boxNotFound` when a run has no word-level box, `.paintFailed` otherwise.
    func painted(_ plan: RedactPlan, maxBytes: Int = 4_194_304) async throws -> RedactedUpload {
        let jpegSource = try await Task.detached(priority: .userInitiated) { () throws -> UIImage in
            let font: (CGFloat) -> CTFont = { UIFont.monospacedSystemFont(ofSize: $0, weight: .bold) as CTFont }
            let brackets = RedactionPainter.bracketsAvailable(font: font(12))
            let width: (String, CGFloat) -> CGFloat = { RedactionPainter.width(of: $0, font: font($1)) }
            var shapes: [PaintShape] = []
            for span in plan.spans {
                guard self.layout.indices.contains(span.line) else { throw PhotoRedactionFailure.boxNotFound }
                let slices = RedactionMapping.slices(start: span.start, end: span.end, in: self.layout[span.line])
                guard !slices.isEmpty else { throw PhotoRedactionFailure.boxNotFound }
                for (position, slice) in slices.enumerated() {
                    let box = try self.box(for: slice)
                    let label = span.draw == "label" && position == 0 ? span.label : nil
                    shapes.append(RedactionPaintPlan.shape(quad: box, label: label, bracketsAvailable: brackets, labelWidth: width))
                }
            }
            for code in self.barcodes {
                shapes.append(RedactionPaintPlan.shape(quad: code, label: nil, labelWidth: width))
            }
            guard let painted = RedactionPainter.paint(self.bitmap, shapes: shapes, font: font) else {
                throw PhotoRedactionFailure.paintFailed
            }
            return UIImage(cgImage: painted)
        }.value
        guard let jpeg = await jpegSource.receiptUploadJPEG(maxBytes: maxBytes) else { throw PhotoRedactionFailure.paintFailed }
        return RedactedUpload(jpeg: jpeg, ocrText: lines.joined(separator: "\n"),
                              attachment: RedactionAttachment(digest: plan.digest))
    }

    /// The word-level box of `slice` in pixels. Never the fragment's own box for a part of it.
    private func box(for slice: FragmentSlice) throws -> RedactQuad {
        guard candidates.indices.contains(slice.fragment), let candidate = candidates[slice.fragment],
              let own = fragments[slice.fragment].quad else { throw PhotoRedactionFailure.boxNotFound }
        let text = candidate.string
        guard slice.range.upperBound <= text.utf16.count else { throw PhotoRedactionFailure.boxNotFound }
        let range = String.Index(utf16Offset: slice.range.lowerBound, in: text)..<String.Index(utf16Offset: slice.range.upperBound, in: text)
        guard let observation = try? candidate.boundingBox(for: range) else { throw PhotoRedactionFailure.boxNotFound }
        let width = CGFloat(bitmap.width), height = CGFloat(bitmap.height)
        func pixel(_ p: CGPoint) -> CGPoint { CGPoint(x: p.x * width, y: (1 - p.y) * height) }
        let box = RedactQuad(topLeft: pixel(observation.topLeft), topRight: pixel(observation.topRight),
                             bottomRight: pixel(observation.bottomRight), bottomLeft: pixel(observation.bottomLeft))
        if RedactionMapping.isWholeRow(box: box, fragment: own, slice: slice) { throw PhotoRedactionFailure.boxNotFound }
        return box
    }
}

/// Read, plan, paint and send one photo (IMAGE_REDACTION.md §4.1). The caller sends the upload and maps its own
/// errors; any failure here means the photo was not sent.
enum PhotoRedaction {
    static func scan<T>(image: UIImage, maxBytes: Int = 4_194_304, send: (RedactedUpload) async throws -> T) async throws -> T {
        let prepared = try await PreparedPhoto.read(image)
        return try await RedactionFlow.run(
            lines: prepared.lines,
            plan: { try await SupabaseManager.shared.redactPlan(lines: $0) },
            paint: { try await prepared.painted($0, maxBytes: maxBytes) },
            send: send)
    }

    /// `scan` for a photo already encoded as a JPEG (a booking's), decoded back to its upright bitmap.
    static func scan<T>(jpeg: Data, send: (RedactedUpload) async throws -> T) async throws -> T {
        guard let image = UIImage(data: jpeg) else { throw PhotoRedactionFailure.paintFailed }
        return try await scan(image: image, send: send)
    }
}
#endif

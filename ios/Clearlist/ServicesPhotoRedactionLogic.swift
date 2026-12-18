//
//  ServicesPhotoRedactionLogic.swift
//  Clearlist
//
//  On-device redaction of the photo of a receipt, bill or booking (GDPR sweep DV-02; spec
//  docs/gdpr/IMAGE_REDACTION.md §3 and §4). Pure logic only: no Vision, no UIKit, no network, so it is tested
//  in `PhotoRedactionTests` and natively with swiftc. It holds the OCR line layout (a port of Android's
//  `OcrLayout`, same constants), the plan's shape and checks, the range-to-fragment mapping, the painting rules
//  (padding, label size), and the fail-closed flow with its single retry on 409 `REDACTION_STALE`.
//  The Vision reader and the Core Graphics painter are in `ServicesPhotoRedactor.swift`.
//

import Foundation
import CoreGraphics

// MARK: - Constants (RENDER in parse-receipt/redact-plan.ts, copied into redact-plan-vectors.json)

nonisolated enum RedactionRender {
    static let version = 1
    static let padding: CGFloat = 0.15
    static let minPaddingPx: CGFloat = 2
    static let labelHeight: CGFloat = 0.6
    static let labelInset: CGFloat = 0.04
    static let minLabelPx: CGFloat = 9
    /// A box for a part of a fragment that matches the fragment's own box this closely is the whole row.
    static let wholeLineTolerance: CGFloat = 0.01
}

// MARK: - Geometry

/// Four corners in the upload bitmap's pixels, top-left origin: top left, top right, bottom right, bottom left
/// (Android's `OcrQuad`).
nonisolated struct RedactQuad: Equatable, Sendable {
    var topLeft: CGPoint
    var topRight: CGPoint
    var bottomRight: CGPoint
    var bottomLeft: CGPoint

    init(topLeft: CGPoint, topRight: CGPoint, bottomRight: CGPoint, bottomLeft: CGPoint) {
        self.topLeft = topLeft; self.topRight = topRight; self.bottomRight = bottomRight; self.bottomLeft = bottomLeft
    }

    init(rect: CGRect) {
        self.init(topLeft: CGPoint(x: rect.minX, y: rect.minY), topRight: CGPoint(x: rect.maxX, y: rect.minY),
                  bottomRight: CGPoint(x: rect.maxX, y: rect.maxY), bottomLeft: CGPoint(x: rect.minX, y: rect.maxY))
    }

    var centre: CGPoint {
        CGPoint(x: (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) / 4,
                y: (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) / 4)
    }

    private static func distance(_ a: CGPoint, _ b: CGPoint) -> CGFloat { hypot(b.x - a.x, b.y - a.y) }

    var width: CGFloat { (Self.distance(topLeft, topRight) + Self.distance(bottomLeft, bottomRight)) / 2 }
    var height: CGFloat { (Self.distance(topLeft, bottomLeft) + Self.distance(topRight, bottomRight)) / 2 }
    /// The slope of the text's top edge, in radians (positive when it runs down to the right).
    var angle: CGFloat { atan2(topRight.y - topLeft.y, topRight.x - topLeft.x) }
    var corners: [CGPoint] { [topLeft, topRight, bottomRight, bottomLeft] }

    /// Whether every corner of `other` is within `tolerance` × this quad's longer side of the same corner here.
    func matches(_ other: RedactQuad, tolerance: CGFloat) -> Bool {
        let slack = tolerance * max(width, height)
        return zip(corners, other.corners).allSatisfy { hypot($0.x - $1.x, $0.y - $1.y) <= slack }
    }
}

// MARK: - OCR layout (Android OcrLayout, same constants)

/// One run of text a recogniser found, with its confidence (0–1) and where it is.
nonisolated struct OcrFragment: Equatable, Sendable {
    var text: String
    var confidence: Float
    var quad: RedactQuad?
}

/// One fragment's place in a printed line: `index` into the fragments given, the UTF-16 offset of its first
/// kept character in the line, how many UTF-16 units it keeps, and how many were trimmed from its start.
nonisolated struct OcrLineFragment: Equatable, Sendable {
    var index: Int
    var offset: Int
    var length: Int
    var trimmed: Int
}

nonisolated struct OcrLayoutLine: Equatable, Sendable {
    var text: String
    var confidence: Float
    var fragments: [OcrLineFragment]
}

nonisolated enum OcrLayout {
    /// Fragments at least this many times wider than tall show the tilt reliably; short ones (prices) don't.
    static let longRun: CGFloat = 3.0
    /// Two fragments share a line when their centres are closer than this share of the shorter one's height.
    static let sameLine: CGFloat = 0.5

    private struct Run {
        let index: Int
        let x: CGFloat
        let y: CGFloat
        let height: CGFloat
    }

    /// Puts the fragments back into the receipt's printed lines, top to bottom: fragments whose centres share a
    /// row, once the photo's tilt is taken out, are joined left to right with one space, each trimmed. Fragments
    /// with no position keep their own lines, after the rest. CR and LF inside a fragment become spaces of the
    /// same UTF-16 length, so offsets stay true to the fragment's own text.
    static func lines(_ fragments: [OcrFragment]) -> [OcrLayoutLine] {
        let placed: [(index: Int, quad: RedactQuad)] = fragments.enumerated().compactMap { index, fragment in
            guard !isBlank(fragment.text), let quad = fragment.quad else { return nil }
            return (index, quad)
        }
        let skew = skew(placed.map(\.quad))
        let cosine = cos(-skew)
        let sine = sin(-skew)
        let runs = placed.map { item -> Run in
            let c = item.quad.centre
            return Run(index: item.index, x: c.x * cosine - c.y * sine, y: c.x * sine + c.y * cosine, height: item.quad.height)
        }.sorted { ($0.y, $0.index) < ($1.y, $1.index) }

        var rows: [[Run]] = []
        for run in runs {
            if let anchor = rows.last?.first, abs(run.y - anchor.y) <= sameLine * min(run.height, anchor.height) {
                rows[rows.count - 1].append(run)
            } else {
                rows.append([run])
            }
        }
        var result: [OcrLayoutLine] = rows.map { row in
            line(of: row.sorted { ($0.x, $0.index) < ($1.x, $1.index) }.map(\.index), fragments)
        }
        for (index, fragment) in fragments.enumerated() where fragment.quad == nil && !isBlank(fragment.text) {
            result.append(line(of: [index], fragments))
        }
        return result
    }

    private static func line(of indices: [Int], _ fragments: [OcrFragment]) -> OcrLayoutLine {
        var text = ""
        var parts: [OcrLineFragment] = []
        var offset = 0
        for (position, index) in indices.enumerated() {
            if position > 0 { text += " "; offset += 1 }
            let (kept, trimmed) = trim(noBreaks(fragments[index].text))
            parts.append(OcrLineFragment(index: index, offset: offset, length: kept.utf16.count, trimmed: trimmed))
            text += kept
            offset += kept.utf16.count
        }
        return OcrLayoutLine(text: text, confidence: indices.map { fragments[$0].confidence }.min() ?? 0, fragments: parts)
    }

    static func isBlank(_ text: String) -> Bool {
        text.unicodeScalars.allSatisfy { CharacterSet.whitespacesAndNewlines.contains($0) }
    }

    /// CR and LF as spaces, unit for unit.
    static func noBreaks(_ text: String) -> String {
        guard text.utf16.contains(where: { $0 == 0x0A || $0 == 0x0D }) else { return text }
        return String(String.UnicodeScalarView(text.unicodeScalars.map { $0 == "\n" || $0 == "\r" ? " " : $0 }))
    }

    /// `text` without its leading and trailing white space, and the UTF-16 units cut from its start.
    static func trim(_ text: String) -> (String, Int) {
        let scalars = Array(text.unicodeScalars)
        var start = 0
        var end = scalars.count
        while start < end, CharacterSet.whitespacesAndNewlines.contains(scalars[start]) { start += 1 }
        while end > start, CharacterSet.whitespacesAndNewlines.contains(scalars[end - 1]) { end -= 1 }
        let cut = String(String.UnicodeScalarView(scalars[0..<start])).utf16.count
        return (String(String.UnicodeScalarView(scalars[start..<end])), cut)
    }

    /// The photo's tilt: the median slope of the long runs, or none when there are none.
    private static func skew(_ quads: [RedactQuad]) -> CGFloat {
        let angles = quads.filter { $0.height > 0 && $0.width >= longRun * $0.height }.map(\.angle).sorted()
        guard !angles.isEmpty else { return 0 }
        let middle = angles.count / 2
        return angles.count % 2 == 1 ? angles[middle] : (angles[middle - 1] + angles[middle]) / 2
    }
}

// MARK: - The plan (section 2.1)

nonisolated struct RedactSpan: Decodable, Equatable, Sendable {
    var line: Int
    var start: Int
    var end: Int
    var kind: String
    var label: String
    /// "label" on the first run of a value, "fill" on the rest.
    var draw: String
}

nonisolated struct RedactPlan: Decodable, Equatable, Sendable {
    var version: Int
    var spans: [RedactSpan]
    var digest: String

    /// Whether the plan is one this build can paint for `lines` (the lines it was asked about): version 1, a 32-digit
    /// lowercase hex digest, and every run inside its line (UTF-16 units, never empty).
    func isUsable(for lines: [String]) -> Bool {
        guard version == RedactionRender.version, digest.count == 32,
              digest.allSatisfy({ $0.isASCII && ($0.isNumber || ("a"..."f").contains($0)) }) else { return false }
        return spans.allSatisfy { span in
            lines.indices.contains(span.line) && span.start >= 0 && span.start < span.end
                && span.end <= lines[span.line].utf16.count && (span.draw == "label" || span.draw == "fill")
        }
    }
}

/// The scan's `redaction` field.
nonisolated struct RedactionAttachment: Equatable, Sendable {
    var digest: String
    var json: [String: Any] { ["version": RedactionRender.version, "digest": digest] }
}

/// What the scan sends: the painted JPEG, the OCR text and the plan's digest (section 2.2).
nonisolated struct RedactedUpload: Sendable {
    var jpeg: Data
    var ocrText: String
    var attachment: RedactionAttachment
}

// MARK: - Failing closed (section 5)

/// Why a photo was not sent. Every case reads the same to the person: the photo stayed on the phone and the
/// on-device reader takes over (`ErrorText` shows `errorDescription` in the existing fallback line).
nonisolated enum PhotoRedactionFailure: Error, Equatable, LocalizedError {
    /// OCR found no text, or only blank lines.
    case noText
    /// The plan call failed, was refused, or was unusable; or a second 409.
    case planFailed
    /// A run's box wasn't found at word level.
    case boxNotFound
    /// Painting or encoding failed.
    case paintFailed
    /// 409 `REDACTION_STALE` from the scan (the flow plans again once).
    case stale

    // OWNER REVIEW: the line shown after "The AI didn't read this receipt, so your phone did. Check the items."
    static let message = "Personal details couldn't be hidden on the photo, so it stayed on your phone."
    var errorDescription: String? { Self.message }
}

nonisolated enum RedactionFlow {
    /// Plan, paint, send; on `.stale` from `send` plan again once with the same lines and repaint the unpainted
    /// bitmap (`paint` always starts from it); a second stale is a plan failure. Anything thrown by `plan` is a
    /// plan failure and `send` is never reached; anything thrown by `paint` is a failure to paint. The
    /// photo is sent only from `send`, only after `paint` returned.
    static func run<T>(lines: [String],
                       plan: ([String]) async throws -> RedactPlan,
                       paint: (RedactPlan) async throws -> RedactedUpload,
                       send: (RedactedUpload) async throws -> T) async throws -> T {
        var attempt = 0
        while true {
            attempt += 1
            let redactPlan: RedactPlan
            do {
                redactPlan = try await plan(lines)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                if Task.isCancelled { throw CancellationError() }
                throw PhotoRedactionFailure.planFailed
            }
            guard redactPlan.isUsable(for: lines) else { throw PhotoRedactionFailure.planFailed }
            let upload: RedactedUpload
            do {
                upload = try await paint(redactPlan)
            } catch let failure as PhotoRedactionFailure {
                throw failure
            } catch {
                throw PhotoRedactionFailure.paintFailed
            }
            do {
                return try await send(upload)
            } catch PhotoRedactionFailure.stale {
                if attempt >= 2 { throw PhotoRedactionFailure.planFailed }
            }
        }
    }
}

// MARK: - Mapping runs to fragments (section 4.1)

/// A run's part in one fragment: the UTF-16 range of the fragment's own (untrimmed) text.
nonisolated struct FragmentSlice: Equatable, Sendable {
    var fragment: Int
    var range: Range<Int>
    /// Whether the range is all of the fragment's kept text.
    var coversFragment: Bool
}

nonisolated enum RedactionMapping {
    /// The fragments `[start, end)` of `line` touches, each with the range in its own text. Empty when none does
    /// (the run is in a join space), which the caller treats as a box not found.
    static func slices(start: Int, end: Int, in line: OcrLayoutLine) -> [FragmentSlice] {
        line.fragments.compactMap { part in
            let lower = max(start, part.offset)
            let upper = min(end, part.offset + part.length)
            guard lower < upper else { return nil }
            return FragmentSlice(fragment: part.index,
                                 range: (lower - part.offset + part.trimmed)..<(upper - part.offset + part.trimmed),
                                 coversFragment: lower == part.offset && upper == part.offset + part.length)
        }
    }

    /// Whether a box Vision gave for part of a fragment is really the fragment's whole box (some Vision versions
    /// answer with the whole row): the span isn't the whole fragment but its box equals the fragment's.
    static func isWholeRow(box: RedactQuad, fragment: RedactQuad, slice: FragmentSlice) -> Bool {
        !slice.coversFragment && box.matches(fragment, tolerance: RedactionRender.wholeLineTolerance)
    }
}

// MARK: - Painting plan (section 3)

/// One filled shape, and the label drawn on it.
nonisolated struct PaintShape: Equatable, Sendable {
    /// The padded box's corners: top left, top right, bottom right, bottom left (pixels, top-left origin).
    var polygon: [CGPoint]
    var label: PaintLabel?
}

nonisolated struct PaintLabel: Equatable, Sendable {
    var text: String
    var fontSize: CGFloat
    var centre: CGPoint
    var angle: CGFloat
}

nonisolated enum RedactionPaintPlan {
    /// `quad` grown on every side by 0.15 × its height, at least 2 px, along the text's own axes. (The painter
    /// clips to the photo.)
    static func padded(_ quad: RedactQuad) -> RedactQuad {
        let pad = max(RedactionRender.padding * quad.height, RedactionRender.minPaddingPx)
        let along = unit(from: quad.topLeft, to: quad.topRight, fallback: CGPoint(x: 1, y: 0))
        let down = unit(from: quad.topLeft, to: quad.bottomLeft, fallback: CGPoint(x: 0, y: 1))
        func moved(_ p: CGPoint, _ sx: CGFloat, _ sy: CGFloat) -> CGPoint {
            CGPoint(x: p.x + sx * pad * along.x + sy * pad * down.x, y: p.y + sx * pad * along.y + sy * pad * down.y)
        }
        return RedactQuad(topLeft: moved(quad.topLeft, -1, -1), topRight: moved(quad.topRight, 1, -1),
                          bottomRight: moved(quad.bottomRight, 1, 1), bottomLeft: moved(quad.bottomLeft, -1, 1))
    }

    private static func unit(from a: CGPoint, to b: CGPoint, fallback: CGPoint) -> CGPoint {
        let length = hypot(b.x - a.x, b.y - a.y)
        return length > 0 ? CGPoint(x: (b.x - a.x) / length, y: (b.y - a.y) / length) : fallback
    }

    /// The label's font size: 0.6 × the padded box height, reduced until the label fits the box width less 0.04
    /// of it on each side; nil below 9 px (the box is filled only). `width(size)` is the label's width at a size.
    static func labelFontSize(paddedWidth: CGFloat, paddedHeight: CGFloat, width: (CGFloat) -> CGFloat) -> CGFloat? {
        var size = RedactionRender.labelHeight * paddedHeight
        let room = paddedWidth * (1 - 2 * RedactionRender.labelInset)
        guard size.isFinite, room > 0 else { return nil }
        while size >= RedactionRender.minLabelPx {
            if width(size) <= room { return size }
            size -= 0.5
        }
        return nil
    }

    /// The label as drawn: exact when the font can draw the brackets, else without them (`REF_1`).
    static func drawnLabel(_ label: String, bracketsAvailable: Bool) -> String {
        bracketsAvailable ? label : label.replacingOccurrences(of: "⟦", with: "").replacingOccurrences(of: "⟧", with: "")
    }

    /// The shape for one box: the padded polygon, and the label when it is wanted and fits.
    static func shape(quad: RedactQuad, label: String?, bracketsAvailable: Bool = true,
                      labelWidth: (String, CGFloat) -> CGFloat) -> PaintShape {
        let box = padded(quad)
        var paintLabel: PaintLabel?
        if let label {
            let text = drawnLabel(label, bracketsAvailable: bracketsAvailable)
            if let size = labelFontSize(paddedWidth: box.width, paddedHeight: box.height, width: { labelWidth(text, $0) }) {
                paintLabel = PaintLabel(text: text, fontSize: size, centre: box.centre, angle: box.angle)
            }
        }
        return PaintShape(polygon: box.corners, label: paintLabel)
    }
}

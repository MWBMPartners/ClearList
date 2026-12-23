//
//  PhotoRedactionTests.swift
//  ClearlistTests
//
//  On-device photo redaction (GDPR sweep DV-02, docs/gdpr/IMAGE_REDACTION.md): the shared vectors in
//  supabase/tests/redact-plan-vectors.json (slicing, the fragment mapping, the constants), the painting plan on
//  synthetic boxes, the OCR layout, the fail-closed flow with its single 409 retry, and a real-pixel check through
//  Core Graphics: the box is black and nothing outside it changes.
//

import Foundation
import CoreGraphics
import CoreText
import Testing
@testable import Clearlist

private struct RedactVectors: Decodable {
    struct Render: Decodable {
        let version: Int; let padding: Double; let minPaddingPx: Double; let labelHeight: Double
        let labelInset: Double; let minLabelPx: Double
    }
    struct Case: Decodable {
        let name: String; let lines: [String]; let ocrText: String; let spans: [RedactSpan]; let covered: [String]; let digest: String
    }
    let render: Render
    let vectors: [Case]

    /// The canonical file, beside the backend tests that generate it.
    static let shared: RedactVectors = {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("supabase/tests/redact-plan-vectors.json")
        do { return try JSONDecoder().decode(RedactVectors.self, from: Data(contentsOf: url)) } catch { fatalError("redact-plan-vectors.json: \(error)") }
    }()
}

private func units(_ text: String, _ range: Range<Int>) -> String {
    String(decoding: Array(text.utf16)[range], as: UTF16.self)
}

private func stacked(_ lines: [String]) -> [OcrFragment] {
    lines.enumerated().compactMap { index, line in
        OcrLayout.isBlank(line) ? nil
            : OcrFragment(text: line, confidence: 1, quad: RedactQuad(rect: CGRect(x: 10, y: CGFloat(index) * 30, width: 400, height: 20)))
    }
}

struct PhotoRedactionTests {

    // MARK: Vectors

    @Test func constantsEqualTheVectorsRender() {
        let render = RedactVectors.shared.render
        #expect(render.version == RedactionRender.version)
        #expect(render.padding == Double(RedactionRender.padding))
        #expect(render.minPaddingPx == Double(RedactionRender.minPaddingPx))
        #expect(render.labelHeight == Double(RedactionRender.labelHeight))
        #expect(render.labelInset == Double(RedactionRender.labelInset))
        #expect(render.minLabelPx == Double(RedactionRender.minLabelPx))
    }

    @Test func slicingGivesTheCoveredTextAndPlansAreUsable() {
        for vector in RedactVectors.shared.vectors {
            #expect(RedactPlan(version: 1, spans: vector.spans, digest: vector.digest).isUsable(for: vector.lines), "\(vector.name)")
            for (index, span) in vector.spans.enumerated() {
                #expect(units(vector.lines[span.line], span.start..<span.end) == vector.covered[index], "\(vector.name) \(index)")
            }
        }
    }

    @Test func oneFragmentPerLineMapsEachRunToItsCharacters() {
        for vector in RedactVectors.shared.vectors {
            let layout = OcrLayout.lines(stacked(vector.lines))
            for (index, span) in vector.spans.enumerated() {
                let (kept, lead) = OcrLayout.trim(vector.lines[span.line])
                guard let line = layout.first(where: { $0.text == kept }) else { Issue.record("\(vector.name): line missing"); continue }
                let slices = RedactionMapping.slices(start: span.start - lead, end: span.end - lead, in: line)
                #expect(slices.count == 1, "\(vector.name) \(index)")
                if let slice = slices.first {
                    #expect(units(vector.lines[span.line], slice.range) == vector.covered[index], "\(vector.name) \(index)")
                }
            }
        }
    }

    @Test func aRunAcrossTwoFragmentsHasABoxInEachAndNeverTheGap() {
        for vector in RedactVectors.shared.vectors {
            for (index, span) in vector.spans.enumerated() {
                let (kept, lead) = OcrLayout.trim(vector.lines[span.line])
                let units16 = Array(kept.utf16)
                guard let split = units16.indices.first(where: { k in
                    k > 1 && k < units16.count - 2 && units16[k] == 32 && units16[k - 1] != 32 && units16[k + 1] != 32
                }) else { continue }
                let left = "  " + String(decoding: units16[0..<split], as: UTF16.self)
                let right = String(decoding: units16[(split + 1)...], as: UTF16.self) + "  "
                let fragments = [OcrFragment(text: left, confidence: 1, quad: RedactQuad(rect: CGRect(x: 0, y: 10, width: 100, height: 20))),
                                 OcrFragment(text: right, confidence: 1, quad: RedactQuad(rect: CGRect(x: 300, y: 10, width: 100, height: 20)))]
                let layout = OcrLayout.lines(fragments)
                #expect(layout.count == 1 && layout[0].text == kept, "\(vector.name)")
                let slices = RedactionMapping.slices(start: span.start - lead, end: span.end - lead, in: layout[0])
                let texts = slices.map { units(fragments[$0.fragment].text, $0.range) }
                // Joined by the one join space (or none), exactly the covered text: the gap is in neither slice.
                #expect(texts.joined(separator: " ") == vector.covered[index] || texts.joined() == vector.covered[index],
                        "\(vector.name) \(index) \(texts)")
                if slices.count == 2 { #expect(slices[0].fragment != slices[1].fragment) }
            }
        }
    }

    /// A value of any kind that goes on on the next line: both halves are covered, each on its own line, and nothing else.
    @Test func bothHalvesOfAWrappedValueAreCovered() throws {
        struct Wrapped: Decodable {
            struct Case: Decodable { let name: String; let lines: [String]; let spans: [RedactSpan]; let covered: [String] }
            let cases: [Case]
        }
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("WrappedRedactionVectors.json")
        let cases = try JSONDecoder().decode(Wrapped.self, from: Data(contentsOf: url)).cases
        #expect(cases.count == 17)
        for wrapped in cases {
            #expect(RedactPlan(version: 1, spans: wrapped.spans, digest: String(repeating: "0", count: 32)).isUsable(for: wrapped.lines), "\(wrapped.name)")
            let layout = OcrLayout.lines(stacked(wrapped.lines))
            #expect(layout.map(\.text) == wrapped.lines, "\(wrapped.name)")
            let slices = wrapped.spans.flatMap { RedactionMapping.slices(start: $0.start, end: $0.end, in: layout[$0.line]) }
            #expect(slices.map(\.fragment) == [0, 1], "\(wrapped.name)")
            #expect(slices.map { units(wrapped.lines[$0.fragment], $0.range) } == wrapped.covered, "\(wrapped.name)")
            #expect(wrapped.spans.map(\.draw) == ["label", "fill"], "\(wrapped.name)")
        }
    }

    // MARK: Layout

    @Test func layoutJoinsColumnsOnOneRowWithTheLowestConfidence() {
        let fragments = [OcrFragment(text: "1.45", confidence: 0.9, quad: RedactQuad(rect: CGRect(x: 300, y: 12, width: 40, height: 20))),
                         OcrFragment(text: "MILK", confidence: 0.5, quad: RedactQuad(rect: CGRect(x: 10, y: 10, width: 60, height: 20))),
                         OcrFragment(text: "TOTAL 2.00", confidence: 0.8, quad: RedactQuad(rect: CGRect(x: 10, y: 50, width: 200, height: 20)))]
        let lines = OcrLayout.lines(fragments)
        #expect(lines.map(\.text) == ["MILK 1.45", "TOTAL 2.00"])
        #expect(lines[0].confidence == 0.5)
        #expect(lines[0].fragments == [OcrLineFragment(index: 1, offset: 0, length: 4, trimmed: 0),
                                       OcrLineFragment(index: 0, offset: 5, length: 4, trimmed: 0)])
    }

    @Test func layoutTakesOutTheTilt() {
        // Two long runs tilted by 0.2 rad; the short price sits on the first run's printed row.
        func tilted(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat) -> RedactQuad {
            let a: CGFloat = 0.2, h: CGFloat = 20
            let dx = cos(a), dy = sin(a)
            let tl = CGPoint(x: x, y: y)
            return RedactQuad(topLeft: tl, topRight: CGPoint(x: x + w * dx, y: y + w * dy),
                              bottomRight: CGPoint(x: x + w * dx - h * dy, y: y + w * dy + h * dx),
                              bottomLeft: CGPoint(x: x - h * dy, y: y + h * dx))
        }
        // On a page tilted by 0.2 rad, the first run's printed row climbs by tan(0.2) per point across, so the
        // price 400 points along it sits 400 * tan(0.2) lower on the photo, not at y = 0.
        let a = tilted(0, 0, 300), price = tilted(400, 400 * tan(0.2), 60), b = tilted(0, 40, 300)
        let lines = OcrLayout.lines([OcrFragment(text: "ITEM ONE", confidence: 1, quad: a),
                                     OcrFragment(text: "ITEM TWO", confidence: 1, quad: b),
                                     OcrFragment(text: "1.99", confidence: 1, quad: price)])
        #expect(lines.map(\.text) == ["ITEM ONE 1.99", "ITEM TWO"])
    }

    // MARK: Painting plan

    @Test func paddingIsFifteenPercentOfHeightAtLeastTwoPixels() {
        let padded = RedactionPaintPlan.padded(RedactQuad(rect: CGRect(x: 100, y: 100, width: 200, height: 20)))
        #expect(padded.topLeft == CGPoint(x: 97, y: 97) && padded.bottomRight == CGPoint(x: 303, y: 123))
        let small = RedactionPaintPlan.padded(RedactQuad(rect: CGRect(x: 10, y: 10, width: 50, height: 4)))
        #expect(small.topLeft == CGPoint(x: 8, y: 8))
    }

    @Test func labelSizeAndItsLimits() {
        #expect(RedactionPaintPlan.labelFontSize(paddedWidth: 206, paddedHeight: 26) { _ in 10 } == 15.6)
        let shrunk = RedactionPaintPlan.labelFontSize(paddedWidth: 40, paddedHeight: 26) { $0 * 4 }
        #expect(shrunk != nil && shrunk! < 15.6 && shrunk! >= 9)
        #expect(RedactionPaintPlan.labelFontSize(paddedWidth: 40, paddedHeight: 26) { $0 * 100 } == nil)
    }

    @Test func shapesLabelOnlyWhereAskedAndDropBracketsWhenTheFontCant() {
        let quad = RedactQuad(rect: CGRect(x: 100, y: 100, width: 200, height: 20))
        let width: (String, CGFloat) -> CGFloat = { text, size in CGFloat(text.count) * size * 0.6 }
        let labelled = RedactionPaintPlan.shape(quad: quad, label: "⟦REF_1⟧", labelWidth: width)
        #expect(labelled.label?.text == "⟦REF_1⟧" && labelled.label?.centre == CGPoint(x: 200, y: 110))
        #expect(RedactionPaintPlan.shape(quad: quad, label: "⟦REF_1⟧", bracketsAvailable: false, labelWidth: width).label?.text == "REF_1")
        #expect(RedactionPaintPlan.shape(quad: quad, label: nil, labelWidth: width).label == nil)
        #expect(labelled.polygon.count == 4)
    }

    @Test func aBoxThatIsTheWholeRowIsRefusedForPartOfIt() {
        let row = RedactQuad(rect: CGRect(x: 0, y: 0, width: 500, height: 20))
        let part = FragmentSlice(fragment: 0, range: 5..<9, coversFragment: false)
        #expect(RedactionMapping.isWholeRow(box: row, fragment: row, slice: part))
        #expect(!RedactionMapping.isWholeRow(box: RedactQuad(rect: CGRect(x: 100, y: 0, width: 60, height: 20)), fragment: row, slice: part))
        #expect(!RedactionMapping.isWholeRow(box: row, fragment: row, slice: FragmentSlice(fragment: 0, range: 0..<9, coversFragment: true)))
    }

    // MARK: Fail closed and the 409 retry

    private final class Counts { var plans = 0, paints = 0, sends = 0 }
    private struct Boom: Error {}
    private static let plan = RedactPlan(version: 1, spans: [], digest: "0758d3e6bad84d88a95f4c36403d7d44")
    private static let upload = RedactedUpload(jpeg: Data([1]), ocrText: "x", attachment: RedactionAttachment(digest: "d"))

    private func run(_ counts: Counts, plan: @escaping () throws -> RedactPlan = { PhotoRedactionTests.plan },
                     paint: @escaping () throws -> RedactedUpload = { PhotoRedactionTests.upload },
                     send: @escaping (Int) throws -> Int = { _ in 7 }) async -> Result<Int, Error> {
        do {
            return .success(try await RedactionFlow.run(lines: ["a"],
                plan: { _ in counts.plans += 1; return try plan() },
                paint: { _ in counts.paints += 1; return try paint() },
                send: { _ in counts.sends += 1; return try send(counts.sends) }))
        } catch { return .failure(error) }
    }

    private func failure(_ result: Result<Int, Error>) -> PhotoRedactionFailure? {
        if case .failure(let error) = result { return error as? PhotoRedactionFailure }
        return nil
    }

    @Test func aPlanWithNoRunsStillSendsThePhoto() async {
        let counts = Counts()
        let result = await run(counts)
        #expect((try? result.get()) == 7 && counts.sends == 1)
    }

    @Test func aFailedOrUnusablePlanSendsNothing() async {
        let counts = Counts()
        #expect(failure(await run(counts, plan: { throw Boom() })) == .planFailed)
        #expect(failure(await run(counts, plan: { RedactPlan(version: 2, spans: [], digest: "x") })) == .planFailed)
        let beyond = RedactPlan(version: 1, spans: [RedactSpan(line: 0, start: 0, end: 9, kind: "ref", label: "⟦REF_1⟧", draw: "label")],
                                digest: "0758d3e6bad84d88a95f4c36403d7d44")
        #expect(failure(await run(counts, plan: { beyond })) == .planFailed)
        #expect(counts.sends == 0)
    }

    @Test func aBoxNotFoundOrAFailedPaintSendsNothing() async {
        let counts = Counts()
        #expect(failure(await run(counts, paint: { throw PhotoRedactionFailure.boxNotFound })) == .boxNotFound)
        #expect(failure(await run(counts, paint: { throw Boom() })) == .paintFailed)
        #expect(counts.sends == 0)
    }

    @Test func aStaleScanPlansAgainOnceAndRepaints() async {
        let counts = Counts()
        let result = await run(counts, send: { n in if n == 1 { throw PhotoRedactionFailure.stale }; return 9 })
        #expect((try? result.get()) == 9)
        #expect(counts.plans == 2 && counts.paints == 2 && counts.sends == 2)
    }

    @Test func aSecondStaleIsAPlanFailure() async {
        let counts = Counts()
        let result = await run(counts, send: { _ in throw PhotoRedactionFailure.stale })
        #expect(failure(result) == .planFailed)
        #expect(counts.plans == 2 && counts.sends == 2)
    }

    @Test func otherScanErrorsPassThroughUntouched() async {
        let counts = Counts()
        let result = await run(counts, send: { _ in throw Boom() })
        #expect(failure(result) == nil && counts.sends == 1 && counts.plans == 1)
    }

    @Test func the409BodyIsStaleOnlyWithItsCode() {
        let stale = Data(#"{"error":"x","code":"REDACTION_STALE"}"#.utf8)
        #expect(throws: PhotoRedactionFailure.stale) { try SupabaseManager.throwIfRedactionStale(status: 409, data: stale) }
        #expect(throws: Never.self) { try SupabaseManager.throwIfRedactionStale(status: 409, data: Data(#"{"error":"x"}"#.utf8)) }
        #expect(throws: Never.self) { try SupabaseManager.throwIfRedactionStale(status: 500, data: stale) }
    }

    @Test func theScanBodiesCarryTheRedactionOnlyWhenPainted() {
        let upload = RedactedUpload(jpeg: Data(), ocrText: "A\nB", attachment: RedactionAttachment(digest: "abc"))
        let bill = SupabaseManager.billScanBody(imageBase64: "x", currencyHint: "GBP", redaction: upload)
        #expect(bill["ocrText"] as? String == "A\nB")
        let redaction = bill["redaction"] as? [String: Any]
        #expect(redaction?["version"] as? Int == 1 && redaction?["digest"] as? String == "abc")
        #expect(SupabaseManager.billScanBody(imageBase64: "x", currencyHint: "GBP")["redaction"] == nil)
        let booking = SupabaseManager.bookingScanBody(source: .imageBase64("x"), today: "2026-12-18", locale: Locale(identifier: "en_GB"),
                                                      trip: nil, redaction: upload)
        #expect(booking["ocrText"] as? String == "A\nB" && booking["redaction"] != nil)
        let text = SupabaseManager.bookingScanBody(source: .text("t"), today: "2026-12-18", locale: Locale(identifier: "en_GB"),
                                                   trip: nil, redaction: upload)
        #expect(text["ocrText"] == nil && text["redaction"] == nil)
    }

    // MARK: Real pixels

    @Test func theBoxIsBlackAndNothingOutsideItChanges() throws {
        let width = 300, height = 120
        let space = try #require(CGColorSpace(name: CGColorSpace.sRGB))
        func bitmap() throws -> CGContext {
            try #require(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space,
                                   bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        }
        let source = try bitmap()
        for y in 0..<height { for x in 0..<width {
            source.setFillColor(CGColor(srgbRed: CGFloat(x % 250 + 3) / 256, green: CGFloat(y * 2 % 250 + 3) / 256, blue: 0.6, alpha: 1))
            source.fill(CGRect(x: x, y: y, width: 1, height: 1))
        } }
        let base = try #require(source.makeImage())
        func pixels(_ image: CGImage) throws -> [UInt8] {
            let context = try bitmap()
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return Array(UnsafeBufferPointer(start: context.data!.assumingMemoryBound(to: UInt8.self), count: width * height * 4))
        }
        let font: (CGFloat) -> CTFont = { CTFontCreateWithName("Menlo-Bold" as CFString, $0, nil) }
        let quad = RedactQuad(rect: CGRect(x: 50, y: 40, width: 120, height: 20))   // padded: x 47..<173, y 37..<63
        let shape = RedactionPaintPlan.shape(quad: quad, label: "⟦REF_1⟧") { RedactionPainter.width(of: $0, font: font($1)) }
        let painted = try #require(RedactionPainter.paint(base, shapes: [shape], font: font))
        let before = try pixels(base), after = try pixels(painted)
        var inside = 0, black = 0, light = 0, outsideChanged = 0
        for y in 0..<height { for x in 0..<width {
            let i = (y * width + x) * 4
            let same = Array(before[i..<i + 4]) == Array(after[i..<i + 4])
            if (47..<173).contains(x) && (37..<63).contains(y) {
                inside += 1
                if after[i] == 0 && after[i + 1] == 0 && after[i + 2] == 0 && after[i + 3] == 255 { black += 1 } else if after[i] > 200 { light += 1 }
            } else if !same { outsideChanged += 1 }
        } }
        #expect(outsideChanged == 0)
        #expect(black * 100 > inside * 85)
        #expect(light > 0, "the label is drawn in white")
    }
}

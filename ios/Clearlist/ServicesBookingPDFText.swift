//
//  ServicesBookingPDFText.swift
//  Clearlist
//
//  GDPR sweep DV-03 (finding DEV-14): a booking PDF is read on the phone before anything is sent. When it has a
//  usable text layer, its text goes through the pasted-booking-text path, which the server turns into
//  placeholders and restores (`docs/gdpr/PII_LAYER.md`). When it has none (a scan), page 1 is rendered and goes
//  through the painted-photo path (`docs/gdpr/IMAGE_REDACTION.md`). The PDF's own bytes are never sent.
//  Pure rules here, so they can be checked with `swiftc` alone; PDFKit only reads the pages.
//

import Foundation
#if canImport(PDFKit)
import PDFKit
#endif

nonisolated enum BookingPDFText {
    /// Fewest non-blank characters a text layer needs to count as text (a stray page number or a stamp is not).
    static let minCharacters = 60
    /// Share of the non-blank characters that must be letters or digits (a garbled or symbol-only layer fails).
    static let minLetterShare = 0.7

    enum Route: Equatable, Sendable {
        /// Send this text as pasted booking text.
        case text(String)
        /// No usable text: render page 1 and send it as a painted photo.
        case firstPagePhoto
    }

    /// True when `text` is enough, and mostly letters and digits.
    static func isUsable(_ text: String) -> Bool {
        var total = 0
        var wanted = 0
        for scalar in text.unicodeScalars where !CharacterSet.whitespacesAndNewlines.contains(scalar) {
            total += 1
            if CharacterSet.alphanumerics.contains(scalar) { wanted += 1 }
        }
        return total >= minCharacters && Double(wanted) / Double(total) >= minLetterShare
    }

    /// The route for the pages' text, first page first.
    static func route(pageTexts: [String]) -> Route {
        let joined = pageTexts.joined(separator: "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
        return isUsable(joined) ? .text(joined) : .firstPagePhoto
    }

    #if canImport(PDFKit)
    /// PDFKit's text, page by page, for at most `maxPages` pages. Empty for a PDF that can't be opened or is locked.
    static func pageTexts(of data: Data, maxPages: Int) -> [String] {
        guard let document = PDFDocument(data: data), !document.isLocked else { return [] }
        return (0..<min(document.pageCount, maxPages)).map { index in
            autoreleasepool { document.page(at: index)?.string ?? "" }
        }
    }
    #endif
}

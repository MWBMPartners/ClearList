//
//  BillScanTests.swift
//  ClearlistTests
//
//  Reading a bill (holiday plan M7, docs/plans/designs/M7-bills.md §3, §5.3, §8.2): parse-receipt's bill
//  reply decodes to a bounded draft, its refusals map as a receipt scan's do, an older server's grocery
//  reply falls back to on-device OCR, OCR's receipt becomes lines in minor units, and the request carries
//  the mode and the currency hint. No network: a scripted transport. Android ports these under the same
//  names (`core/data` `BillScannerTest`).
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct BillScanTests {
    private func json(_ object: Any) throws -> Data { try JSONSerialization.data(withJSONObject: object) }

    /// The design's sample reply (§3.4).
    private var sample: [String: Any] {
        ["bill": ["merchant": "Dishoom Covent Garden", "date": "2026-11-07", "currency": "GBP", "currencyFromReceipt": true,
                  "lines": [["name": "Peroni", "quantity": 3, "unitPriceMinor": 550, "totalMinor": 1650],
                            ["name": "House Black Dal", "quantity": 1, "unitPriceMinor": NSNull(), "totalMinor": 895]],
                  "subtotalMinor": 9840, "serviceMinor": 1230, "tipMinor": NSNull(), "taxMinor": NSNull(),
                  "taxIncludedMinor": 1640, "discountMinor": NSNull(), "totalMinor": 11070],
         "freeScansRemaining": 2, "freeScansPerMonth": 4, "resetsAt": "2026-12-01T00:00:00Z"]
    }

    @Test func billRepliesDecodeToDrafts() throws {
        let response = try SupabaseManager.billResponse(status: 200, data: try json(sample))
        #expect(response.balance == ScanBalance(remaining: 2, perMonth: 4, resetsAt: SupabaseTimestamp.parse("2026-12-01T00:00:00Z")))
        let draft = BillScanService.draft(from: try #require(response.bill), hint: "EUR")
        #expect(draft.source == .scan && draft.currency == "GBP" && draft.currencyFromReceipt)
        #expect(draft.merchant == "Dishoom Covent Garden" && draft.billDate == "2026-11-07")
        #expect(draft.lines.map(\.name) == ["Peroni", "House Black Dal"])
        #expect(draft.lines.map(\.quantity) == [3, 1] && draft.lines.map(\.totalMinor) == [1650, 895])
        #expect(draft.lines.map(\.unitPriceMinor) == [550, nil])
        #expect(draft.service == BillMath.Extra(amountMinor: 1230, split: .proRata))
        #expect(draft.tip == .zero && draft.tax == .zero && draft.discount == .zero)
        #expect(draft.taxIncludedMinor == 1640 && draft.receiptTotalMinor == 11070)

        // What the device trusts no server for: bounds, a real date, a valid currency, readable lines.
        var lines: [[String: Any]] = [
            ["name": String(repeating: "é", count: 250), "quantity": 5000, "unitPriceMinor": -5, "totalMinor": 100],
            ["name": "Chai", "quantity": NSNull(), "unitPriceMinor": NSNull(), "totalMinor": 2_000_000_000],
            ["name": "   ", "quantity": 1, "unitPriceMinor": NSNull(), "totalMinor": 300],
            ["name": "Broken", "quantity": 1, "totalMinor": "lots"],
        ]
        lines += (0..<320).map { ["name": "Line \($0)", "quantity": 1, "unitPriceMinor": NSNull(), "totalMinor": 1] }
        let odd: [String: Any] = ["bill": ["merchant": "  ", "date": "2026-02-30", "currency": "xx1", "currencyFromReceipt": true,
                                           "lines": lines, "discountMinor": -200]]
        let bounded = BillScanService.draft(from: try #require(try SupabaseManager.billResponse(status: 200, data: try json(odd)).bill),
                                            hint: "EUR")
        #expect(bounded.currency == "EUR" && !bounded.currencyFromReceipt, "An unreadable currency is the hint, and flagged")
        #expect(bounded.merchant == nil && bounded.billDate == nil)
        #expect(BillDraft.validDate("2024-02-29") == "2024-02-29" && BillDraft.validDate("1969-12-31") == nil
                && BillDraft.validDate("2026-1-07") == nil, "A real date in the server's range, written yyyy-MM-dd")
        #expect(bounded.lines.count == ServerBounds.billMaxLines, "At most 300 lines; an empty name and an undecodable line are dropped")
        #expect(bounded.lines[0].name.unicodeScalars.count == ServerBounds.billLineNameLength)
        #expect(bounded.lines[0].quantity == 999 && bounded.lines[0].unitPriceMinor == nil)
        #expect(bounded.lines[1].quantity == 1 && bounded.lines[1].totalMinor == ServerBounds.billMaxMinor)
        #expect(bounded.lines[2].name == "Line 0")
        #expect(bounded.discount.amountMinor == 200)
        let guessed = BillScanService.draft(from: try #require(try SupabaseManager.billResponse(
            status: 200, data: try json(["bill": ["currency": NSNull(), "lines": [["name": "Tea", "totalMinor": 250]]]])).bill), hint: nil)
        #expect(guessed.currency == "GBP" && !guessed.currencyFromReceipt && guessed.lines[0].quantity == 1)
    }

    @Test func scanLimitAndRateLimitMapAsForReceipts() async throws {
        let limit = try json(["code": "scan_limit", "error": "You've used your 4 free AI scans this month.",
                              "freeScansRemaining": 0, "freeScansPerMonth": 4, "resetsAt": "2026-12-01T00:00:00Z"])
        // The receipt path's own refusals map the same way for a bill.
        let receiptLimit = #expect(throws: ScanLimitError.self) { try SupabaseManager.receiptResponse(status: 402, data: limit) }
        let billLimit = #expect(throws: ScanLimitError.self) { try SupabaseManager.billResponse(status: 402, data: limit) }
        #expect(billLimit?.balance.remaining == 0 && billLimit?.balance.perMonth == 4)
        #expect(receiptLimit?.errorDescription == billLimit?.errorDescription)
        let rateLimited = #expect(throws: SupabaseError.self) {
            try SupabaseManager.billResponse(status: 429, data: try json(["error": "Too many scan attempts."]))
        }
        guard case .rateLimited(let message)? = rateLimited else { Issue.record("not rate limited"); return }
        #expect(message == "Too many scan attempts.")
        let refused = #expect(throws: SupabaseError.self) {
            try SupabaseManager.billResponse(status: 422, data: try json(["error": "Couldn't find any items on this bill."]))
        }
        guard case .httpError(422, let reason)? = refused else { Issue.record("not a 422"); return }
        #expect(reason == "Couldn't find any items on this bill.")

        // A refused AI scan says why, and OCR reads the bill.
        var ocr = BillDraft(currency: "GBP", source: .scan)
        ocr.lines = [BillDraft.Line(name: "Peroni", totalMinor: 550)]
        let outcome = await BillScanService.outcome(signedIn: true, ai: { throw try #require(billLimit) }, ocr: { ocr })
        #expect(outcome.draft == ocr && outcome.aiFallbackMessage == billLimit?.errorDescription)
    }

    @Test func anOldServerReplyFallsBackToOCR() async throws {
        // A server before bill mode reads it as a grocery receipt.
        let grocery = try json(["receipt": ["storeName": "Tesco", "items": [] as [Any]], "freeScansRemaining": 3])
        #expect(throws: BillScanError.unavailable) { try SupabaseManager.billResponse(status: 200, data: grocery) }
        #expect(BillScanError.unavailable.errorDescription == "Bill reading isn't available yet.")

        var ocr = BillDraft(currency: "GBP", source: .scan)
        ocr.lines = [BillDraft.Line(name: "Dal", totalMinor: 895)]
        let fallback = await BillScanService.outcome(signedIn: true, ai: {
            _ = try SupabaseManager.billResponse(status: 200, data: grocery)
            return BillDraft()
        }, ocr: { ocr })
        #expect(fallback.draft == ocr && fallback.aiFallbackMessage == "Bill reading isn't available yet.")

        // Signed out: OCR only, with nothing to explain, and the AI is never asked.
        var asked = false
        let signedOut = await BillScanService.outcome(signedIn: false, ai: { asked = true; return BillDraft() }, ocr: { ocr })
        #expect(!asked && signedOut.aiFallbackMessage == nil && signedOut.draft == ocr)
        // The AI's draft when it reads the bill.
        var read = BillDraft(currency: "EUR", source: .scan)
        read.lines = [BillDraft.Line(name: "Vino", totalMinor: 2400)]
        let ai = await BillScanService.outcome(signedIn: true, ai: { read }, ocr: { ocr })
        #expect(ai.draft == read && ai.aiFallbackMessage == nil)
    }

    @Test func ocrLinesBecomeDraftLinesInMinorUnits() {
        func item(_ name: String, _ quantity: Int, _ total: Double, unit: Double? = nil) -> ParsedReceiptItem {
            ParsedReceiptItem(name: name, normalizedName: name.lowercased(), emoji: "🍽️", category: .other, quantity: quantity,
                              unitPrice: unit ?? total / Double(max(quantity, 1)), totalPrice: total, confidence: 0.9,
                              needsReview: false)
        }
        var receipt = ParsedReceipt()
        receipt.items = [item("Peroni", 3, 16.5, unit: 5.5), item("Dal", 1, 8.95), item("Promo", 1, -2.0), item("Naan", 0, 2.125),
                         item("Feast", 5000, 120.0)]
        receipt.total = 146.13
        let draft = BillScanService.draft(fromOCR: receipt, currency: "GBP")
        #expect(draft.source == .scan && draft.currency == "GBP" && !draft.currencyFromReceipt)
        #expect(draft.merchant == nil, "\"Unknown Store\" isn't a merchant")
        #expect(draft.lines.map(\.name) == ["Peroni", "Dal", "Naan", "Feast"])
        #expect(draft.lines.map(\.totalMinor) == [1650, 895, 213, 12000], "Rounded half up at the ISO exponent")
        #expect(draft.lines.map(\.quantity) == [3, 1, 1, 999])
        #expect(draft.lines[0].unitPriceMinor == 550 && draft.lines[1].unitPriceMinor == nil)
        #expect(draft.discount.amountMinor == 200, "A negative line comes off as discount")
        #expect(draft.receiptTotalMinor == 14613)

        receipt.storeName = "Dishoom"
        receipt.items = [item("Ramen", 1, 1500)]
        receipt.total = nil
        let yen = BillScanService.draft(fromOCR: receipt, currency: "JPY")
        #expect(yen.merchant == "Dishoom" && yen.lines[0].totalMinor == 1500 && yen.receiptTotalMinor == nil)
        #expect(BillScanService.ocrMinor(12.3456, code: "KWD") == 12346)
        #expect(BillScanService.ocrMinor(.nan, code: "GBP") == nil && BillScanService.ocrMinor(.infinity, code: "GBP") == nil)
    }

    @MainActor final class Transport {
        var requests: [URLRequest] = []
        let reply: Data
        init(reply: Data) { self.reply = reply }
        func handle(_ request: URLRequest) -> (Data, URLResponse) {
            requests.append(request)
            return (reply, HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
    }

    @Test func requestsCarryTheModeAndCurrencyHint() async throws {
        let transport = Transport(reply: try json(sample))
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(3600),
                                      userId: "u1")
        let manager = SupabaseManager(transport: { await transport.handle($0) }, session: session)
        var requests: [URLRequest] { transport.requests }

        let response = try await manager.parseBill(imageBase64: "/9j/AA==", currencyHint: "EUR")
        #expect(response.bill?.lines.count == 2)
        let request = try #require(requests.last)
        #expect(request.url?.path == "/functions/v1/parse-receipt" && request.httpMethod == "POST" && request.timeoutInterval == 90)
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer token")
        let body = try #require(try JSONSerialization.jsonObject(with: request.httpBody ?? Data()) as? [String: Any])
        #expect(body as NSDictionary == ["mode": "bill", "imageBase64": "/9j/AA==", "currencyHint": "EUR"])

        // A hint the server would drop isn't sent.
        for hint in ["eur", "EURO", "", nil] as [String?] {
            _ = try await manager.parseBill(imageBase64: "/9j/AA==", currencyHint: hint)
            let sent = try #require(try JSONSerialization.jsonObject(with: requests.last?.httpBody ?? Data()) as? [String: Any])
            #expect(Set(sent.keys) == ["mode", "imageBase64"], "hint \(hint ?? "nil")")
        }

        // The announcement's request (M7 §4.1).
        _ = try await manager.notifyBill(listID: UUID(uuidString: "00000000-0000-4000-8000-0000000000B1")!,
                                         billID: UUID(uuidString: "00000000-0000-4000-8000-0000000000C1")!)
        let notify = try #require(requests.last)
        #expect(notify.url?.path == "/functions/v1/list-notify" && notify.timeoutInterval == 20)
        let notifyBody = try #require(try JSONSerialization.jsonObject(with: notify.httpBody ?? Data()) as? [String: Any])
        #expect(notifyBody as NSDictionary == ["listId": "00000000-0000-4000-8000-0000000000b1", "kind": "bill",
                                               "billId": "00000000-0000-4000-8000-0000000000c1"])
    }
}

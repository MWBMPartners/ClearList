//
//  ScanAllowanceTests.swift
//  ClearlistTests
//
//  The monthly AI scan allowance: parse-receipt replies from old and new
//  servers, the 402 scan-limit refusal, and the allowance text.
//

import Foundation
import Testing
@testable import Clearlist

private func json(_ text: String) -> Data { Data(text.utf8) }

private let receiptJSON = """
"receipt": {"storeName": "Tesco", "date": "2026-10-15", "paymentMethod": null, "subtotal": null, "tax": null,
            "total": 1.5, "items": [{"name": "Milk", "normalizedName": "milk", "quantity": 1,
                                     "unitPrice": 1.5, "totalPrice": 1.5, "confidence": 0.95}]}
"""

private func utc(_ string: String) -> Date {
    ISO8601DateFormatter().date(from: string) ?? .distantPast
}

private let gb = Locale(identifier: "en_GB")

@MainActor
@Suite struct ScanReceiptResponseTests {
    @Test func olderServersWithoutAllowanceFieldsStillDecode() throws {
        let data = json(#"{\#(receiptJSON), "scansUsedToday": 3, "scansRemaining": 17}"#)
        let response = try SupabaseManager.receiptResponse(status: 200, data: data)
        #expect(response.receipt.items.map(\.name) == ["Milk"])
        #expect(response.balance == nil)
    }

    @Test func newServersReportTheAllowance() throws {
        let data = json(#"""
        {\#(receiptJSON), "scansUsedToday": 7, "scansRemaining": 23, "freeScansRemaining": 23,
         "freeScansPerMonth": 30, "resetsAt": "2026-11-01T00:00:00.000Z"}
        """#)
        let response = try SupabaseManager.receiptResponse(status: 200, data: data)
        #expect(response.balance == ScanBalance(remaining: 23, perMonth: 30, resetsAt: utc("2026-11-01T00:00:00Z")))
    }

    @Test func scanLimitRefusalIsTypedWithTheResetDate() {
        let data = json(#"""
        {"error": "You've used your 30 free AI scans this month.", "code": "scan_limit", "freeScansRemaining": 0,
         "freeScansPerMonth": 30, "resetsAt": "2026-11-01T00:00:00Z"}
        """#)
        do {
            _ = try SupabaseManager.receiptResponse(status: 402, data: data)
            Issue.record("A 402 scan_limit must throw")
        } catch let limit as ScanLimitError {
            #expect(limit.message == "You've used your 30 free AI scans this month.")
            #expect(limit.balance.remaining == 0)
            #expect(limit.balance.resetsAt == utc("2026-11-01T00:00:00Z"))
            #expect(limit.errorDescription?.hasPrefix("You've used your 30 free AI scans this month. Resets ") == true)
        } catch {
            Issue.record("Expected ScanLimitError, got \(error)")
        }
    }

    @Test func otherRefusalsKeepTheirExistingErrors() {
        #expect(ScanLimitError.from(status: 402, data: json(#"{"error": "Payment required"}"#)) == nil)
        #expect(ScanLimitError.from(status: 403, data: json(#"{"code": "scan_limit"}"#)) == nil)
        #expect(throws: SupabaseError.self) {
            try SupabaseManager.receiptResponse(status: 402, data: json(#"{"error": "Payment required"}"#))
        }
        do {
            _ = try SupabaseManager.receiptResponse(status: 429, data: json(#"{"error": "Too many failed scans"}"#))
            Issue.record("429 must throw")
        } catch SupabaseError.rateLimited(let message) {
            #expect(message == "Too many failed scans")
        } catch {
            Issue.record("Expected rateLimited, got \(error)")
        }
    }

    @Test func aPersonalKeyIsUsedOnceTheAllowanceRunsOut() {
        let limit = ScanLimitError(balance: ScanBalance(remaining: 0, resetsAt: nil), message: "")
        #expect(ClaudeReceiptService.shouldRetryWithPersonalKey(after: limit))
    }
}

@MainActor
@Suite struct ScanBalanceTests {
    @Test func balanceRPCDecodesAnObjectOrARow() throws {
        let object = json(#"{"freeScansRemaining": 23, "freeScansPerMonth": 30, "resetsAt": "2026-11-01T00:00:00Z"}"#)
        let row = json(#"[{"freeScansRemaining": 5}]"#)
        #expect(try ScanBalance.decodeRPC(object).remaining == 23)
        let fromRow = try ScanBalance.decodeRPC(row)
        #expect(fromRow.perMonth == ScanBalance.defaultPerMonth)
        #expect(fromRow.resetsAt == nil)
        #expect(throws: (any Error).self) { try ScanBalance.decodeRPC(json("[]")) }
    }

    @Test func negativeCountsReadAsZero() throws {
        let balance = try ScanBalance.decodeRPC(json(#"{"freeScansRemaining": -2, "freeScansPerMonth": -30}"#))
        #expect(balance.remaining == 0)
        #expect(balance.perMonth == 0)
    }

    @Test func allowanceText() {
        let balance = ScanBalance(remaining: 23, perMonth: 30, resetsAt: utc("2026-11-01T00:00:00Z"))
        #expect(ScanBalanceText.summary(balance) == "23 of 30 left this month")
        #expect(ScanBalanceText.scannerLine(balance) == "AI scans: 23 of 30 left this month")
        let empty = ScanBalance(remaining: 0, resetsAt: utc("2026-11-01T00:00:00Z"))
        #expect(ScanBalanceText.scannerLine(empty).hasPrefix("No AI scans left · Resets "))
    }

    @Test func resetDateIsTheFirstOfNextMonthInUTC() {
        let reported = ScanBalance(remaining: 0, resetsAt: utc("2026-11-01T00:00:00Z"))
        #expect(ScanBalanceText.resets(reported, locale: gb) == "Resets 1 Nov")
        // Older servers send no date: the next UTC month start, even late on the last day.
        let unknown = ScanBalance(remaining: 3, resetsAt: nil)
        #expect(ScanBalanceText.resets(unknown, now: utc("2026-10-31T23:30:00Z"), locale: gb) == "Resets 1 Nov")
        #expect(ScanBalanceText.resets(unknown, now: utc("2026-12-16T09:00:00Z"), locale: gb) == "Resets 1 Jan")
        #expect(ScanBalance.startOfNextMonthUTC(after: utc("2026-10-16T12:00:00Z")) == utc("2026-11-01T00:00:00Z"))
    }
}

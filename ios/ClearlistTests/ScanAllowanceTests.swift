//
//  ScanAllowanceTests.swift
//  ClearlistTests
//
//  The monthly AI scan allowance: parse-receipt replies from old and new
//  servers, the 402 scan-limit refusal, and the allowance text.
//

import Combine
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
        {\#(receiptJSON), "scansUsedToday": 1, "scansRemaining": 3, "freeScansRemaining": 3,
         "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00.000Z"}
        """#)
        let response = try SupabaseManager.receiptResponse(status: 200, data: data)
        #expect(response.balance == ScanBalance(remaining: 3, perMonth: 4, resetsAt: utc("2026-11-01T00:00:00Z")))
    }

    @Test func scanLimitRefusalIsTypedWithTheResetDate() {
        let data = json(#"""
        {"error": "You've used your 4 free AI scans this month.", "code": "scan_limit", "freeScansRemaining": 0,
         "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00Z"}
        """#)
        do {
            _ = try SupabaseManager.receiptResponse(status: 402, data: data)
            Issue.record("A 402 scan_limit must throw")
        } catch let limit as ScanLimitError {
            #expect(limit.message == "You've used your 4 free AI scans this month.")
            #expect(limit.balance.remaining == 0)
            #expect(limit.balance.resetsAt == utc("2026-11-01T00:00:00Z"))
            #expect(limit.errorDescription?.hasPrefix("You've used your 4 free AI scans this month. Resets ") == true)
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
        let object = json(#"{"freeScansRemaining": 3, "freeScansPerMonth": 4, "resetsAt": "2026-11-01T00:00:00Z"}"#)
        let row = json(#"[{"freeScansRemaining": 5}]"#)
        #expect(try ScanBalance.decodeRPC(object).remaining == 3)
        let fromRow = try ScanBalance.decodeRPC(row)
        #expect(fromRow.perMonth == ScanBalance.defaultPerMonth)
        #expect(fromRow.resetsAt == nil)
        #expect(throws: (any Error).self) { try ScanBalance.decodeRPC(json("[]")) }
    }

    @Test func negativeCountsReadAsZero() throws {
        let balance = try ScanBalance.decodeRPC(json(#"{"freeScansRemaining": -2, "freeScansPerMonth": -4}"#))
        #expect(balance.remaining == 0)
        #expect(balance.perMonth == 0)
    }

    @Test func allowanceText() {
        let balance = ScanBalance(remaining: 3, perMonth: 4, resetsAt: utc("2026-11-01T00:00:00Z"))
        #expect(ScanBalanceText.summary(balance) == "3 of 4 left this month")
        #expect(ScanBalanceText.scannerLine(balance) == "AI scans: 3 of 4 left this month")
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

// MARK: - The allowance held for the account (TB1 IOS-T07)

/// A reply from the scan-balance RPC, or the network failing.
private func scanReply(_ status: Int, _ json: String) -> (Data, URLResponse) {
    (Data(json.utf8), HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

/// `ScanAllowance.shared` holds the paid-scan quota a parse-receipt reply or the balance RPC reported, for the account
/// whose lease the request started under. It reads `SupabaseManager.shared`, which the test host leaves signed out, so
/// these watch what it records (`objectWillChange`, the one way a recorded balance shows while signed out) and what it
/// offers (`current`). Serialized: they share the app's one allowance.
@MainActor
@Suite(.serialized) struct ScanAllowanceLeaseTests {
    @Test func staleLeaseNeverRecordsABalance() {
        let allowance = ScanAllowance.shared
        let manager = SupabaseManager.shared
        let current = manager.accountLease
        var recorded = 0
        let watch = allowance.objectWillChange.sink { _ in recorded += 1 }
        defer { watch.cancel() }
        let balance = ScanBalance(remaining: 2, perMonth: 4, resetsAt: utc("2026-12-01T00:00:00Z"))

        // A reply that started under another account, or an earlier sign-in of this one, is dropped.
        allowance.record(balance, lease: AccountLease(scope: "another-account", generation: current.generation))
        allowance.record(balance, lease: AccountLease(scope: current.scope, generation: UUID()))
        #expect(recorded == 0)
        // A reply without a balance (an older server) changes nothing.
        allowance.record(nil, lease: current)
        #expect(recorded == 0)
        // The current lease's balance is kept.
        allowance.record(balance, lease: current)
        #expect(recorded == 1)
        // …and offered only to a signed-in account of that scope: signed out (the test host), none is shown.
        if manager.isAuthenticated {
            #expect(allowance.current == balance)
        } else {
            #expect(allowance.current == nil)
        }
    }

    @Test func refreshSignedOutAsksNothingAndKeepsTheLastBalance() async {
        let allowance = ScanAllowance.shared
        guard !SupabaseManager.shared.isAuthenticated else { return }   // the test host is signed out
        var recorded = 0
        let watch = allowance.objectWillChange.sink { _ in recorded += 1 }
        defer { watch.cancel() }
        await allowance.refresh()
        #expect(recorded == 0 && allowance.current == nil)
    }

    /// What `refresh` asks and reads (`SupabaseManager.fetchScanBalance`, through a stub transport): a POST to the RPC
    /// with an empty body, decoded as the allowance; offline it throws, which `refresh` drops (`try?`), recording nothing,
    /// so the last balance stays.
    @Test func balanceRPCIsReadAndOfflineThrows() async throws {
        let offline = TestBox(false)
        let asked = TestBox<[URLRequest]>([])
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(3600),
                                      userId: "00000000-0000-4000-8000-0000000000b7")
        let manager = SupabaseManager(transport: { request in
            asked.value.append(request)
            if offline.value { throw URLError(.notConnectedToInternet) }
            return scanReply(200, #"{"freeScansRemaining": 1, "freeScansPerMonth": 4, "resetsAt": "2026-12-01T00:00:00Z"}"#)
        }, session: session)
        let balance = try await manager.fetchScanBalance()
        #expect(balance == ScanBalance(remaining: 1, perMonth: 4, resetsAt: utc("2026-12-01T00:00:00Z")))
        let request = try #require(asked.value.first)
        #expect(request.httpMethod == "POST" && request.url?.path == "/rest/v1/rpc/clearlist_scan_balance")
        #expect(request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? NSDictionary } == [:])
        #expect(ScanBalanceText.scannerLine(balance) == "AI scans: 1 of 4 left this month")
        offline.value = true
        await #expect(throws: URLError.self) { try await manager.fetchScanBalance() }
    }
}

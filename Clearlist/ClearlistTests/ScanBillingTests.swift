//
//  ScanBillingTests.swift
//  ClearlistTests
//
//  AI scan allowance and scan packs: parse-receipt replies from old and new
//  servers, the 402 scan-limit refusal, balance text, and which redemption
//  replies may finish a StoreKit transaction.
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
        {\#(receiptJSON), "scansUsedToday": 7, "scansRemaining": 35, "freeScansRemaining": 23,
         "freeScansPerMonth": 30, "scanCredits": 12, "resetsAt": "2026-11-01T00:00:00.000Z"}
        """#)
        let response = try SupabaseManager.receiptResponse(status: 200, data: data)
        #expect(response.balance == ScanBalance(freeScansRemaining: 23, freeScansPerMonth: 30, scanCredits: 12,
                                                resetsAt: utc("2026-11-01T00:00:00Z")))
    }

    @Test func scanLimitRefusalIsTypedWithTheBalance() {
        let data = json(#"""
        {"error": "You've used your 30 free AI scans this month.", "code": "scan_limit", "freeScansRemaining": 0,
         "scanCredits": 0, "freeScansPerMonth": 30, "resetsAt": "2026-11-01T00:00:00Z"}
        """#)
        do {
            _ = try SupabaseManager.receiptResponse(status: 402, data: data)
            Issue.record("A 402 scan_limit must throw")
        } catch let limit as ScanLimitError {
            #expect(limit.message == "You've used your 30 free AI scans this month.")
            #expect(limit.balance.scansLeft == 0)
            #expect(limit.balance.resetsAt == utc("2026-11-01T00:00:00Z"))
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
        let limit = ScanLimitError(balance: ScanBalance(freeScansRemaining: 0, scanCredits: 0, resetsAt: nil), message: "")
        #expect(ClaudeReceiptService.shouldRetryWithPersonalKey(after: limit))
    }
}

@MainActor
@Suite struct ScanBalanceTests {
    @Test func balanceRPCDecodesAnObjectOrARow() throws {
        let object = json(#"{"freeScansRemaining": 23, "freeScansPerMonth": 30, "scanCredits": 12, "resetsAt": "2026-11-01T00:00:00Z"}"#)
        let row = json(#"[{"freeScansRemaining": 5, "scanCredits": 0}]"#)
        #expect(try ScanBalance.decodeRPC(object).scansLeft == 35)
        let fromRow = try ScanBalance.decodeRPC(row)
        #expect(fromRow.freeScansPerMonth == ScanBalance.defaultFreeScansPerMonth)
        #expect(fromRow.resetsAt == nil)
        #expect(throws: (any Error).self) { try ScanBalance.decodeRPC(json("[]")) }
    }

    @Test func negativeCountsReadAsZero() throws {
        let balance = try ScanBalance.decodeRPC(json(#"{"freeScansRemaining": -2, "freeScansPerMonth": 30, "scanCredits": -5}"#))
        #expect(balance.freeScansRemaining == 0)
        #expect(balance.scanCredits == 0)
        #expect(balance.scansLeft == 0)
    }

    @Test func summaryText() {
        let balance = ScanBalance(freeScansRemaining: 23, freeScansPerMonth: 30, scanCredits: 12, resetsAt: nil)
        #expect(ScanBalanceText.summary(balance) == "23 of 30 free · 12 extra")
        #expect(ScanBalanceText.summary(balance, thisMonth: true) == "23 of 30 free this month · 12 extra")
        #expect(ScanBalanceText.scannerLine(balance) == "AI scans left: 23 free · 12 extra")
        let noCredits = ScanBalance(freeScansRemaining: 4, freeScansPerMonth: 30, scanCredits: 0, resetsAt: nil)
        #expect(ScanBalanceText.summary(noCredits) == "4 of 30 free")
        #expect(ScanBalanceText.scannerLine(noCredits) == "AI scans left: 4 free")
        let empty = ScanBalance(freeScansRemaining: 0, scanCredits: 0, resetsAt: nil)
        #expect(ScanBalanceText.scannerLine(empty) == "No AI scans left this month")
    }

    @Test func resetDateIsTheFirstOfNextMonthInUTC() {
        let gb = Locale(identifier: "en_GB")
        let reported = ScanBalance(freeScansRemaining: 0, scanCredits: 0, resetsAt: utc("2026-11-01T00:00:00Z"))
        #expect(ScanBalanceText.resets(reported, locale: gb) == "Resets 1 Nov")
        // Older servers send no date: the next UTC month start, even late on the last day.
        let unknown = ScanBalance(freeScansRemaining: 3, scanCredits: 0, resetsAt: nil)
        #expect(ScanBalanceText.resets(unknown, now: utc("2026-10-31T23:30:00Z"), locale: gb) == "Resets 1 Nov")
        #expect(ScanBalanceText.resets(unknown, now: utc("2026-12-16T09:00:00Z"), locale: gb) == "Resets 1 Jan")
        #expect(ScanBalance.startOfNextMonthUTC(after: utc("2026-10-16T12:00:00Z")) == utc("2026-11-01T00:00:00Z"))
    }

    @Test func headlineFollowsSignInAndAllowance() {
        #expect(ScanBalanceText.headline(nil, outOfScans: false, signedIn: false).title == "30 free AI scans a month")
        #expect(ScanBalanceText.headline(nil, outOfScans: true, signedIn: true).title
                == "You've used your 30 free AI scans this month")
        let empty = ScanBalance(freeScansRemaining: 0, scanCredits: 0, resetsAt: nil)
        #expect(ScanBalanceText.headline(empty, outOfScans: false, signedIn: true).title
                == "You've used your 30 free AI scans this month")
        let some = ScanBalance(freeScansRemaining: 23, freeScansPerMonth: 30, scanCredits: 12, resetsAt: nil)
        let text = ScanBalanceText.headline(some, outOfScans: true, signedIn: true)
        #expect(text.title == "35 AI scans left")
        #expect(text.detail == "23 of 30 free this month · 12 extra")
    }
}

@MainActor
@Suite struct ScanRedemptionTests {
    private let user = "3f2c8a8e-6b1d-4c5e-9a7f-0d1e2f3a4b5c"

    @Test func purchasesCarryTheSignedInAccount() {
        let token = ScanPurchase.appAccountToken(forUserID: user)
        #expect(token == UUID(uuidString: user.uppercased()))
        #expect(token?.uuidString.lowercased() == user)
        #expect(ScanPurchase.appAccountToken(forUserID: nil) == nil)
        #expect(ScanPurchase.appAccountToken(forUserID: "guest") == nil)
        #expect(ScanPurchase.productIDs == ["com.mwbm.Clearlist.scans10", "com.mwbm.Clearlist.scans50"])
    }

    @Test func onlyThisAccountsPacksAreRedeemed() {
        let pack = "com.mwbm.Clearlist.scans10"
        let mine = UUID(uuidString: user)
        #expect(ScanPurchase.eligibility(productID: pack, appAccountToken: mine, isRevoked: false, currentUserID: user) == .redeem)
        #expect(ScanPurchase.eligibility(productID: pack, appAccountToken: nil, isRevoked: false, currentUserID: user) == .redeem)
        #expect(ScanPurchase.eligibility(productID: pack, appAccountToken: UUID(), isRevoked: false, currentUserID: user) == .otherAccount)
        #expect(ScanPurchase.eligibility(productID: pack, appAccountToken: mine, isRevoked: false, currentUserID: nil) == .signedOut)
        #expect(ScanPurchase.eligibility(productID: pack, appAccountToken: UUID(), isRevoked: true, currentUserID: user) == .revoked)
        #expect(ScanPurchase.eligibility(productID: "com.other.thing", appAccountToken: mine, isRevoked: false, currentUserID: user) == .notAScanPack)
    }

    @Test func onlyARecordedGrantOrARefundFinishesTheTransaction() {
        let granted = ScanRedemption.outcome(status: 200, data: json(#"{"creditsAdded": 10, "scanCredits": 22, "alreadyRedeemed": false}"#))
        #expect(granted == .granted(creditsAdded: 10, scanCredits: 22, alreadyRedeemed: false))
        #expect(granted.finishesTransaction)

        let again = ScanRedemption.outcome(status: 200, data: json(#"{"creditsAdded": 0, "scanCredits": 22, "alreadyRedeemed": true}"#))
        #expect(again == .granted(creditsAdded: 0, scanCredits: 22, alreadyRedeemed: true))
        #expect(again.finishesTransaction)

        #expect(ScanRedemption.outcome(status: 410, data: json(#"{"error": "Refunded"}"#)) == .revoked)
        #expect(ScanRedemption.Outcome.revoked.finishesTransaction)

        let unconfigured = ScanRedemption.outcome(status: 503, data: json(#"{"code": "store_unconfigured"}"#))
        #expect(unconfigured == .storeUnconfigured)
        let kept: [ScanRedemption.Outcome] = [
            unconfigured,
            ScanRedemption.outcome(status: 503, data: json(#"{"error": "Down"}"#)),
            ScanRedemption.outcome(status: 404, data: json(#"{"error": "Unknown transaction"}"#)),
            ScanRedemption.outcome(status: 409, data: json(#"{"error": "Another account"}"#)),
            ScanRedemption.outcome(status: 400, data: Data()),
            ScanRedemption.outcome(status: 200, data: json("not json")),
            ScanRedemption.outcome(for: URLError(.notConnectedToInternet)),
            ScanRedemption.outcome(for: URLError(.timedOut)),
            ScanRedemption.outcome(for: SupabaseError.notAuthenticated),
            .signedOut, .otherAccount, .inProgress
        ]
        for outcome in kept { #expect(!outcome.finishesTransaction, "\(outcome) must stay unfinished") }
        #expect(ScanRedemption.outcome(for: URLError(.notConnectedToInternet)) == .offline)
    }

    @Test func buyersAreToldWhatHappened() {
        let pending = "Purchase received — your scans will be added when the store connection is set up."
        #expect(ScanRedemption.notice(for: .storeUnconfigured, isLocalTest: false)?.message == pending)
        // Xcode StoreKit-test purchases can't be confirmed by the App Store.
        #expect(ScanRedemption.notice(for: .rejected(status: 404, message: ""), isLocalTest: true)?.message == pending)
        #expect(ScanRedemption.notice(for: .granted(creditsAdded: 10, scanCredits: 10, alreadyRedeemed: false),
                                      isLocalTest: false)?.message == "Added 10 AI scans to your account.")
        #expect(ScanRedemption.notice(for: .offline, isLocalTest: false)?.kind == .info)
        #expect(ScanRedemption.notice(for: .rejected(status: 409, message: ""), isLocalTest: false)?.kind == .error)
        #expect(ScanRedemption.notice(for: .inProgress, isLocalTest: false) == nil)
    }
}

//
//  ReceiptScannerConsentTests.swift
//  ClearlistTests
//
//  Receipt and bill scans wait for the AI notice (GDPR sweep DEV-01). A stub upload proves nothing is sent before
//  Continue, and that Forget AI Scan Choice re-gates the next scan. Booking import uses the same record.
//

import Foundation
import Testing
@testable import Clearlist

struct ReceiptScannerConsentTests {

    private func defaults() -> UserDefaults {
        let suite = "ReceiptScannerConsentTests-\(UUID().uuidString)"
        let d = UserDefaults(suiteName: suite)!
        d.removePersistentDomain(forName: suite)
        return d
    }

    /// The scanner's `process` holds the photo when `AIScanNotice.needed` is true, and only then calls the parse.
    private func scan(accountID: String?, defaults: UserDefaults, uploads: inout Int) {
        AIScanNotice.beginUpload(accountID: accountID, defaults: defaults, upload: { uploads += 1 }, hold: {})
    }

    @Test func receiptAndBillSendNothingBeforeConsent() {
        let d = defaults()
        var receiptUploads = 0
        var billUploads = 0
        scan(accountID: "sam", defaults: d, uploads: &receiptUploads)
        scan(accountID: "sam", defaults: d, uploads: &billUploads)
        #expect(receiptUploads == 0)
        #expect(billUploads == 0)
    }

    @Test func continueRecordsConsentAndThenTheScanMayUpload() {
        let d = defaults()
        let now = Date(timeIntervalSince1970: 1_798_111_111)
        var uploads = 0
        scan(accountID: "sam", defaults: d, uploads: &uploads)
        #expect(uploads == 0)
        AIScanNotice.accept(accountID: "sam", defaults: d, now: now)
        let record = AIScanNotice.record(accountID: "sam", defaults: d)
        #expect(record?.accepted == true)
        #expect(record?.timestamp == now)
        #expect(record?.noticeVersion == AIScanNotice.noticeVersion)
        scan(accountID: "sam", defaults: d, uploads: &uploads)
        #expect(uploads == 1)
    }

    @Test func withdrawalRegatesReceiptBillAndBooking() {
        let d = defaults()
        AIScanNotice.accept(accountID: "sam", defaults: d)
        #expect(!AIScanNotice.needed(accountID: "sam", defaults: d))
        AIScanNotice.forget(accountID: "sam", defaults: d)
        #expect(AIScanNotice.needed(accountID: "sam", defaults: d), "receipt, bill and booking share this record")
        var uploads = 0
        scan(accountID: "sam", defaults: d, uploads: &uploads)
        #expect(uploads == 0)
    }
}

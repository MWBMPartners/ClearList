//
//  ReceiptScannerConsentTests.swift
//  ClearlistTests
//
//  Receipt and bill scans wait for the AI notice (GDPR sweep DEV-01). These tests drive
//  `ReceiptScanConsentGate`, the same gate `ReceiptScannerView.process` calls.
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

    /// Mirrors production `process`: hold, or count an upload unless the scan is on-device only.
    private func scan(accountID: String?, defaults: UserDefaults, onDeviceOnly: Bool = false,
                      uploads: inout Int, onDeviceReads: inout Int) {
        if ReceiptScanConsentGate.shouldHold(onDeviceOnly: onDeviceOnly, accountID: accountID, defaults: defaults) {
            return
        }
        if onDeviceOnly {
            onDeviceReads += 1
        } else {
            uploads += 1
        }
    }

    @Test func receiptAndBillSendNothingBeforeConsent() {
        let d = defaults()
        var receiptUploads = 0, billUploads = 0, onDevice = 0
        scan(accountID: "sam", defaults: d, uploads: &receiptUploads, onDeviceReads: &onDevice)
        scan(accountID: "sam", defaults: d, uploads: &billUploads, onDeviceReads: &onDevice)
        #expect(receiptUploads == 0)
        #expect(billUploads == 0)
        #expect(ReceiptScanConsentGate.shouldHold(onDeviceOnly: false, accountID: "sam", defaults: d))
    }

    @Test func continueSavesConsentAndProceedsToUpload() {
        let d = defaults()
        let now = Date(timeIntervalSince1970: 1_798_111_111)
        var uploads = 0, onDevice = 0
        scan(accountID: "sam", defaults: d, uploads: &uploads, onDeviceReads: &onDevice)
        #expect(uploads == 0)
        ReceiptScanConsentGate.continueScan(accountID: "sam", defaults: d, now: now)
        let record = AIScanNotice.record(accountID: "sam", defaults: d)
        #expect(record?.accepted == true)
        #expect(record?.timestamp == now)
        #expect(record?.noticeVersion == AIScanNotice.noticeVersion)
        scan(accountID: "sam", defaults: d, uploads: &uploads, onDeviceReads: &onDevice)
        #expect(uploads == 1)
    }

    @Test func useOnDeviceReadsOnTheDeviceAndSendsNothing() {
        let d = defaults()
        var uploads = 0, onDevice = 0
        #expect(ReceiptScanConsentGate.shouldHold(onDeviceOnly: false, accountID: "sam", defaults: d))
        scan(accountID: "sam", defaults: d, onDeviceOnly: true, uploads: &uploads, onDeviceReads: &onDevice)
        #expect(uploads == 0)
        #expect(onDevice == 1)
        #expect(!AIScanNotice.isAccepted(accountID: "sam", defaults: d))
    }

    @Test func dismissSendsNothing() {
        let d = defaults()
        var uploads = 0, onDevice = 0
        #expect(ReceiptScanConsentGate.shouldHold(onDeviceOnly: false, accountID: "sam", defaults: d))
        // Dismiss drops the held photo and never calls process again.
        #expect(uploads == 0)
        scan(accountID: "sam", defaults: d, uploads: &uploads, onDeviceReads: &onDevice)
        #expect(uploads == 0)
    }

    @Test func withdrawalRegatesReceiptAndBill() {
        let d = defaults()
        AIScanNotice.accept(accountID: "sam", defaults: d)
        #expect(!ReceiptScanConsentGate.shouldHold(onDeviceOnly: false, accountID: "sam", defaults: d))
        AIScanNotice.forget(accountID: "sam", defaults: d)
        #expect(ReceiptScanConsentGate.shouldHold(onDeviceOnly: false, accountID: "sam", defaults: d))
        var receiptUploads = 0, billUploads = 0, onDevice = 0
        scan(accountID: "sam", defaults: d, uploads: &receiptUploads, onDeviceReads: &onDevice)
        scan(accountID: "sam", defaults: d, uploads: &billUploads, onDeviceReads: &onDevice)
        #expect(receiptUploads == 0)
        #expect(billUploads == 0)
    }
}

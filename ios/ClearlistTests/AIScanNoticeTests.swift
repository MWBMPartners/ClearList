//
//  AIScanNoticeTests.swift
//  ClearlistTests
//
//  The one-time notice before the first AI scan (GDPR sweep DEV-01): shown when signed in and not yet accepted,
//  remembered per account, never for a signed-out scan. A Continue is a revocable record (accepted, timestamp,
//  noticeVersion). A pre-v2 bare boolean or an older notice version re-prompts.
//

import Foundation
import Testing
@testable import Clearlist

struct AIScanNoticeTests {

    private func defaults() -> UserDefaults {
        let suite = "AIScanNoticeTests-\(UUID().uuidString)"
        let d = UserDefaults(suiteName: suite)!
        d.removePersistentDomain(forName: suite)
        return d
    }

    @Test func neededUntilAcceptedPerAccount() {
        let d = defaults()
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        AIScanNotice.accept(accountID: "A", defaults: d)
        #expect(!AIScanNotice.needed(accountID: "a", defaults: d))
        #expect(AIScanNotice.needed(accountID: "B", defaults: d))
    }

    @Test func continueRecordsAcceptedTimestampAndNoticeVersion() {
        let d = defaults()
        let now = Date(timeIntervalSince1970: 1_798_000_000)
        AIScanNotice.accept(accountID: "A", defaults: d, now: now)
        let record = AIScanNotice.record(accountID: "a", defaults: d)
        #expect(record?.accepted == true)
        #expect(record?.noticeVersion == AIScanNotice.noticeVersion)
        #expect(record?.timestamp == now)
        #expect(AIScanNotice.isRemembered(accountID: "A", defaults: d))
    }

    @Test func forgettingTheChoiceBringsTheNoticeBack() {
        let d = defaults()
        #expect(!AIScanNotice.isRemembered(accountID: "A", defaults: d))
        AIScanNotice.accept(accountID: "A", defaults: d)
        AIScanNotice.accept(accountID: "B", defaults: d)
        #expect(AIScanNotice.isRemembered(accountID: "a", defaults: d))
        AIScanNotice.forget(accountID: "A", defaults: d)
        #expect(!AIScanNotice.isRemembered(accountID: "a", defaults: d))
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)
        #expect(AIScanNotice.isRemembered(accountID: "B", defaults: d))
        #expect(!AIScanNotice.isRemembered(accountID: nil, defaults: d))
    }

    @Test func notShownSignedOut() {
        #expect(!AIScanNotice.needed(accountID: nil, defaults: defaults()))
    }

    @Test func legacyBooleanAndOlderNoticeVersionRepromptWithoutCrashing() {
        let d = defaults()
        d.set(true, forKey: "clearlist.aiScanNotice.a")
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)
        #expect(!AIScanNotice.isRemembered(accountID: "A", defaults: d))

        d.set(["accepted": true, "timestamp": Date(), "noticeVersion": 1] as [String: Any],
              forKey: "clearlist.aiScanNotice.a")
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        #expect(AIScanNotice.record(accountID: "A", defaults: d)?.noticeVersion == 1)

        d.set("not-a-record", forKey: "clearlist.aiScanNotice.a")
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)
    }

    @Test func incompleteOrCorruptRecordsAreRejected() {
        let d = defaults()
        let key = "clearlist.aiScanNotice.a"

        d.set(["accepted": true, "noticeVersion": 2] as [String: Any], forKey: key)
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))

        d.set(["accepted": true, "timestamp": "yesterday", "noticeVersion": 2] as [String: Any], forKey: key)
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)

        d.set(["timestamp": Date(), "noticeVersion": 2] as [String: Any], forKey: key)
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)

        d.set(["accepted": false, "timestamp": Date(), "noticeVersion": 2] as [String: Any], forKey: key)
        #expect(AIScanNotice.record(accountID: "A", defaults: d)?.accepted == false)
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))

        d.set([:] as [String: Any], forKey: key)
        #expect(AIScanNotice.record(accountID: "A", defaults: d) == nil)
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
    }

    @Test func wordingNamesAnthropicWhatIsSentAndPromisesNoRemoval() {
        #expect(AIScanNotice.title == "Read with AI")
        #expect(!AIScanNotice.title.hasSuffix("?"))
        #expect(AIScanNotice.message.contains("Anthropic"))
        #expect(AIScanNotice.message.contains("photo"))
        #expect(AIScanNotice.message.contains("extracted text"))
        #expect(AIScanNotice.message.contains("Settings"))
        #expect(AIScanNotice.message.contains("may still be shared"))
        #expect(AIScanNotice.message.contains("By continuing, you agree"))
        #expect(!AIScanNotice.message.contains("blacked out"))
        #expect(AIScanNotice.bookingMessage.contains("Anthropic"))
        #expect(AIScanNotice.bookingMessage.contains("booking's text"))
        #expect(AIScanNotice.bookingMessage.contains("photo and extracted text"))
        #expect(AIScanNotice.continueButton == "Continue")
        #expect(AIScanNotice.onDeviceButton == "Use On-Device")
        #expect(AIScanNotice.cancelButton == "Cancel")
    }

    @MainActor @Test func deletingAccountAClearsOnlyThatAccountsConsent() {
        let d = defaults()
        AIScanNotice.accept(accountID: "a", defaults: d)
        AIScanNotice.accept(accountID: "b", defaults: d)
        AccountDataMigration.removeDeletedAccountConsent(scope: "a", defaults: d)
        #expect(AIScanNotice.record(accountID: "a", defaults: d) == nil)
        #expect(AIScanNotice.needed(accountID: "a", defaults: d))
        #expect(AIScanNotice.isAccepted(accountID: "b", defaults: d))
    }
}

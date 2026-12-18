//
//  AIScanNoticeTests.swift
//  ClearlistTests
//
//  The one-time notice before the first AI scan (GDPR sweep DEV-01): shown when signed in and not yet accepted,
//  remembered per account, never for a signed-out scan.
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

    @Test func forgettingTheChoiceBringsTheNoticeBack() {
        let d = defaults()
        #expect(!AIScanNotice.isRemembered(accountID: "A", defaults: d))
        AIScanNotice.accept(accountID: "A", defaults: d)
        AIScanNotice.accept(accountID: "B", defaults: d)
        #expect(AIScanNotice.isRemembered(accountID: "a", defaults: d))
        AIScanNotice.forget(accountID: "A", defaults: d)
        #expect(!AIScanNotice.isRemembered(accountID: "a", defaults: d))
        #expect(AIScanNotice.needed(accountID: "A", defaults: d))
        #expect(AIScanNotice.isRemembered(accountID: "B", defaults: d))
        #expect(!AIScanNotice.isRemembered(accountID: nil, defaults: d))
    }

    @Test func notShownSignedOut() {
        #expect(!AIScanNotice.needed(accountID: nil, defaults: defaults()))
    }

    @Test func wordingNamesWhatIsSentAndTheOtherChoice() {
        #expect(AIScanNotice.message.contains("Anthropic"))
        #expect(AIScanNotice.message.contains("90 days"))
        #expect(AIScanNotice.message.contains("on this device"))
        #expect(AIScanNotice.message.contains("may still be shared with Anthropic"))
        #expect(AIScanNotice.message.contains("If you continue, you agree"))
        #expect(!AIScanNotice.message.contains("blacked out"))
        #expect(AIScanNotice.continueButton == "Continue")
        #expect(AIScanNotice.onDeviceButton == "Use On-Device")
    }
}

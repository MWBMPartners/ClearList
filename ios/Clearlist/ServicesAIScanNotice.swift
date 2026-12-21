//
//  ServicesAIScanNotice.swift
//  Clearlist
//
//  The one-time notice before the first AI scan of a receipt, a bill or a booking (GDPR sweep DEV-01). The photo
//  and its extracted text, or the booking text, go through our server to Anthropic to be read, so a person is told
//  that once, per account, before it happens. Receipts and bills can be read on the device instead. Nothing here
//  sends anything. The Android twin is `AiScanNotice`.
//
//  OWNER REVIEW: `title`, `message`, `bookingMessage`, `continueButton`, `onDeviceButton` and `cancelButton` are
//  drafts. Each claim is checked against the code: the Edge function `parse-receipt` does not store the image or
//  the booking (it holds them only for the request), it records a usage row (time, endpoint, model, token counts,
//  success; `clearlist_api_usage`) that a daily job deletes after 90 days, and the on-device reader is
//  `ReceiptScannerService`. A booking PDF's bytes stay on the phone (DV-03): its text, or a photo of page 1, is sent.
//

import Foundation

/// The remembered Continue on the AI notice: accepted, when, and which notice wording.
struct AIScanConsent: Equatable {
    var accepted: Bool
    var timestamp: Date
    var noticeVersion: Int
}

enum AIScanNotice {

    /// Bumped when the notice wording changes, so an older Continue is asked again.
    static let noticeVersion = 2

    // OWNER REVIEW: notice wording.
    static let title = "Read with AI"
    static let message = "ClearList sends this photo and its extracted text to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings."
    static let bookingMessage = "ClearList sends this booking's text, or its photo and extracted text, to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings."
    static let continueButton = "Continue"
    static let onDeviceButton = "Use On-Device"
    static let cancelButton = "Cancel"

    /// The notice is per account, so a second account on this phone sees it too.
    private static func key(_ accountID: String) -> String { "clearlist.aiScanNotice.\(accountID.lowercased())" }

    /// The stored record, or nil when there is none, it is a legacy boolean, or it cannot be read.
    static func record(accountID: String, defaults: UserDefaults = .standard) -> AIScanConsent? {
        guard let object = defaults.object(forKey: key(accountID)) else { return nil }
        // Pre-v2: a bare boolean. Leave it in place and re-prompt; never treat it as the current notice.
        if object is Bool { return nil }
        guard let dict = object as? [String: Any] else { return nil }
        let accepted = (dict["accepted"] as? Bool) ?? false
        let version = intValue(dict["noticeVersion"]) ?? 0
        let timestamp = dateValue(dict["timestamp"]) ?? Date(timeIntervalSince1970: 0)
        return AIScanConsent(accepted: accepted, timestamp: timestamp, noticeVersion: version)
    }

    static func isAccepted(accountID: String, defaults: UserDefaults = .standard) -> Bool {
        guard let record = record(accountID: accountID, defaults: defaults) else { return false }
        return record.accepted && record.noticeVersion == noticeVersion
    }

    static func accept(accountID: String, defaults: UserDefaults = .standard, now: Date = Date()) {
        defaults.set(
            [
                "accepted": true,
                "timestamp": now,
                "noticeVersion": noticeVersion,
            ] as [String: Any],
            forKey: key(accountID)
        )
    }

    /// Withdraws "Continue" for this account, so the notice shows again before the next AI scan (Settings ▸ Receipt AI ▸
    /// Forget AI Scan Choice). OWNER REVIEW: consent is as easy to withdraw as to give.
    static func forget(accountID: String, defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: key(accountID))
    }

    /// Whether this account's "Continue" is remembered, so there is something to forget.
    static func isRemembered(accountID: String?, defaults: UserDefaults = .standard) -> Bool {
        guard let accountID else { return false }
        return isAccepted(accountID: accountID, defaults: defaults)
    }

    /// Whether to show the notice before this scan: the scan will go through our server (signed in) and this
    /// account hasn't continued past the current notice. A signed-out scan with the person's own key goes straight
    /// to Anthropic under their own account, which Settings already says when the key is added.
    static func needed(accountID: String?, defaults: UserDefaults = .standard) -> Bool {
        guard let accountID else { return false }
        return !isAccepted(accountID: accountID, defaults: defaults)
    }

    /// Runs `upload` only when the notice is not needed. Otherwise `hold` keeps the work until Continue.
    /// Tests pass a stub `upload` so a decline can be shown to send nothing.
    static func beginUpload(accountID: String?, defaults: UserDefaults = .standard,
                            upload: () -> Void, hold: () -> Void) {
        if needed(accountID: accountID, defaults: defaults) {
            hold()
        } else {
            upload()
        }
    }

    // OWNER REVIEW: the line shown when a scan was read with the person's own key.
    static let personalKeyLine = "Read with your own Anthropic key."

    private static func intValue(_ value: Any?) -> Int? {
        if let n = value as? Int { return n }
        if let n = value as? NSNumber { return n.intValue }
        return nil
    }

    private static func dateValue(_ value: Any?) -> Date? {
        if let date = value as? Date { return date }
        if let interval = value as? TimeInterval { return Date(timeIntervalSince1970: interval) }
        if let interval = value as? Double { return Date(timeIntervalSince1970: interval) }
        if let n = value as? NSNumber { return Date(timeIntervalSince1970: n.doubleValue) }
        return nil
    }
}

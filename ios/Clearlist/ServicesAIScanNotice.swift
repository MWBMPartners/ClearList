//
//  ServicesAIScanNotice.swift
//  Clearlist
//
//  The one-time notice before the first AI scan of a receipt or a bill (GDPR sweep DEV-01). The photo goes
//  through our server to Anthropic to be read, so a person is told that once, per account, before it happens
//  and can read on the device instead. Nothing here sends anything. The Android twin is `AiScanNotice`.
//
//  OWNER REVIEW: `title`, `message`, `continueButton` and `onDeviceButton` are drafts. Each claim is checked
//  against the code: the Edge function `parse-receipt` does not store the image (it holds it only for the
//  request), it records a usage row (time, endpoint, model, token counts, success; `clearlist_api_usage`)
//  that a daily job deletes after 90 days, and the on-device reader is `ReceiptScannerService`.
//

import Foundation

enum AIScanNotice {

    // OWNER REVIEW: notice wording.
    static let title = "Read With AI?"
    static let message = "To read this photo, ClearList sends it through our server to Anthropic, our AI provider. We remove the personal details we can find first, but some information on the photo may still be shared with Anthropic. Our server doesn't keep the photo; it keeps a record of the scan (the time, the model and whether it worked) for 90 days. If you continue, you agree to this. You can read it on this device instead, and nothing leaves your phone."
    static let continueButton = "Continue"
    static let onDeviceButton = "Use On-Device"

    /// The notice is per account, so a second account on this phone sees it too.
    private static func key(_ accountID: String) -> String { "clearlist.aiScanNotice.\(accountID.lowercased())" }

    static func isAccepted(accountID: String, defaults: UserDefaults = .standard) -> Bool {
        defaults.bool(forKey: key(accountID))
    }

    static func accept(accountID: String, defaults: UserDefaults = .standard) {
        defaults.set(true, forKey: key(accountID))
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
    /// account hasn't continued past it. A signed-out scan with the person's own key goes straight to Anthropic
    /// under their own account, which Settings already says when the key is added.
    static func needed(accountID: String?, defaults: UserDefaults = .standard) -> Bool {
        guard let accountID else { return false }
        return !isAccepted(accountID: accountID, defaults: defaults)
    }

    // OWNER REVIEW: the line shown when a scan was read with the person's own key.
    static let personalKeyLine = "Read with your own Anthropic key."
}

//
//  ServicesInboxSafariCapture.swift
//  Clearlist
//
//  What the "Save to ClearList" Safari extension puts into the Smart Inbox (S2-08). The extension reads
//  only the page URL, the title and the user's current text selection (activeTab), never the page body,
//  form fields or cookies. This file parses that message and writes to the same App Group outbox the
//  share extension uses, with the contract's `ios_safari` channel. Persist first; the reply only ever
//  says "Saved on device". Shared with the extension, so Foundation only. Nothing is logged.
//

import Foundation

/// One page the user chose to save, already bounded.
nonisolated struct InboxSafariPage: Equatable, Sendable {
    static let messageType = "save_page"
    static let maxURLLength = 2048
    static let maxTitleLength = 300
    static let maxSelectionCharacters = 20_000

    let url: String
    let title: String?
    let selection: String?

    /// Parses the message from the extension's script. Nil for an unknown message type or an unusable URL.
    /// Extra keys are ignored; the title and selection are trimmed and clipped.
    init?(message: Any?) {
        guard let body = message as? [String: Any], body["type"] as? String == Self.messageType,
              let raw = body["url"] as? String else { return nil }
        let link = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !link.isEmpty, link.count <= Self.maxURLLength, !link.contains(where: \.isWhitespace),
              let parsed = URL(string: link), ["http", "https"].contains(parsed.scheme?.lowercased()),
              parsed.host?.isEmpty == false else { return nil }
        url = link
        let title = (body["title"] as? String).map { InboxLimits.clip($0.trimmingCharacters(in: .whitespacesAndNewlines), scalars: Self.maxTitleLength) }
        self.title = title?.isEmpty == false ? title : nil
        let selection = (body["selection"] as? String).map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxSelectionCharacters)) }
        self.selection = selection?.isEmpty == false ? selection : nil
    }
}

nonisolated struct InboxSafariResult: Equatable, Sendable {
    enum Outcome: String, Sendable { case saved, smartFilingOff, unavailable, signInRequired, invalid, failed }
    var outcome: Outcome
    var saved = 0

    /// One honest line. "Saved on device" only when the outbox write happened.
    var message: String {
        switch outcome {
        case .saved: return "Saved on device. ClearList sends it when it can."
        case .smartFilingOff: return InboxSafariCapture.smartFilingOffMessage
        case .signInRequired: return InboxOutbox.signInMessage
        case .unavailable: return "Couldn't save: open ClearList and sign in first. Nothing was saved."
        case .invalid: return "Couldn't save that page. Nothing was saved."
        case .failed: return "Couldn't save that. Nothing was saved."
        }
    }

    var reply: [String: Any] { ["status": outcome.rawValue, "message": message] }
}

nonisolated struct InboxSafariCapture {
    /// The contract's public channel for Safari captures.
    static let channel = "ios_safari"
    static let smartFilingOffMessage = "Smart filing is off, so nothing was saved. Turn it on in ClearList Settings."

    var outbox: InboxOutbox?
    var scope: @Sendable () -> String?
    var smartFilingEnabled: @Sendable () -> Bool = { InboxSmartFiling.isEnabled }

    /// Handles one message from the extension. An unknown message returns nil (ignored, no reply content).
    func handle(message: Any?) -> InboxSafariResult? {
        guard let body = message as? [String: Any], body["type"] as? String == InboxSafariPage.messageType else { return nil }
        guard smartFilingEnabled() else { return InboxSafariResult(outcome: .smartFilingOff) }
        guard let page = InboxSafariPage(message: message) else { return InboxSafariResult(outcome: .invalid) }
        guard let outbox, let scope = scope() else { return InboxSafariResult(outcome: .unavailable) }
        guard !InboxOutbox.isGuest(scope) else { return InboxSafariResult(outcome: .signInRequired) }
        return save(page, outbox: outbox, scope: scope)
    }

    /// The link first, then the selection (when there is one) under the same capture.
    func save(_ page: InboxSafariPage, outbox: InboxOutbox, scope: String) -> InboxSafariResult {
        let captureID = UUID()
        var saved = 0
        do {
            try outbox.enqueueURL(page.url, scope: scope, captureID: captureID, title: page.title, channel: Self.channel)
            saved += 1
            if let selection = page.selection {
                try outbox.enqueueText(selection, scope: scope, captureID: captureID, title: page.title, channel: Self.channel)
                saved += 1
            }
        } catch {
            if (error as? InboxOutboxError) == .signInRequired { return InboxSafariResult(outcome: .signInRequired) }
            // The link is the part that matters: if it was saved, the page is saved.
            if saved == 0 { return InboxSafariResult(outcome: .failed) }
        }
        return InboxSafariResult(outcome: .saved, saved: saved)
    }
}

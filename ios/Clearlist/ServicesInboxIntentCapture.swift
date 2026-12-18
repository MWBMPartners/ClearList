//
//  ServicesInboxIntentCapture.swift
//  Clearlist
//
//  What "Save to ClearList" (Shortcuts, Siri, the Action Button) puts into the Smart Inbox (S2-06).
//  The same App Group outbox and upload path as the share extension, with the contract's `ios_shortcut`
//  channel. Persist first; the result only ever says "Saved on device". Nothing here claims a server
//  receipt: that arrives later through the normal reconcile. Nothing is logged: no names, URLs or text.
//

import Foundation
import UniformTypeIdentifiers

/// One thing a shortcut hands over, as plain values.
nonisolated enum InboxIntentItem: Equatable, Sendable {
    case text(String)
    case link(URL)
    /// A file on disk (already readable by this process) with its type, when known.
    case file(URL, name: String?, type: UTType?)
}

nonisolated struct InboxIntentResult: Equatable, Sendable {
    var saved: [UUID] = []
    var unsupported = 0
    var tooLarge = 0
    var failed = 0
    /// Past the per-capture item cap.
    var skipped = 0
    /// Smart filing is off: nothing was saved.
    var smartFilingOff = false
    /// No signed-in account on this device, or no App Group storage: nothing was saved.
    var unavailable = false
    /// Guest mode (sign-in skipped): Smart Inbox has no account to send to, so nothing was saved (P1-L16).
    var signInRequired = false

    var savedCount: Int { saved.count }

    /// One honest line. "Saved on device" only when the outbox write happened; never "received" or "uploaded".
    var message: String {
        if smartFilingOff { return InboxIntentCapture.smartFilingOffMessage }
        if signInRequired { return InboxOutbox.signInMessage }
        if unavailable { return "Couldn't save: open ClearList and sign in first. Nothing was saved." }
        if savedCount == 0 {
            if tooLarge > 0 { return "Nothing saved: that file is too large (10 MB at most)." }
            if unsupported > 0 { return "Nothing saved: ClearList takes text, links, PDFs and photos." }
            return "Couldn't save that. Nothing was saved."
        }
        var line = savedCount == 1 ? "Saved on device." : "Saved \(savedCount) items on device."
        line += " ClearList sends \(savedCount == 1 ? "it" : "them") when it can."
        let missed = unsupported + tooLarge + skipped + failed
        if missed > 0 { line += " \(missed) not saved." }
        return line
    }
}

nonisolated struct InboxIntentCapture {
    /// The contract's public channel for Shortcuts and Siri captures.
    static let channel = "ios_shortcut"
    static let smartFilingOffMessage = "Smart filing is off, so nothing was saved. Turn it on in ClearList Settings."

    var outbox: InboxOutbox?
    /// The signed-in account's scope (the caller reads `AppGroupService.activeAccountScope()` on the main actor).
    var scope: @Sendable () -> String?
    var smartFilingEnabled: @Sendable () -> Bool = { InboxSmartFiling.isEnabled }

    private static let fileTypes: [(type: UTType, mime: String)] = [
        (.pdf, "application/pdf"), (.png, "image/png"), (.jpeg, "image/jpeg"), (.heic, "image/heic"), (.heif, "image/heif"),
    ]

    /// Persists every item to the outbox in one capture. Synchronous and bounded: files are streamed.
    func save(_ items: [InboxIntentItem]) -> InboxIntentResult {
        var result = InboxIntentResult()
        guard smartFilingEnabled() else { result.smartFilingOff = true; return result }
        guard let outbox, let scope = scope() else { result.unavailable = true; return result }
        guard !InboxOutbox.isGuest(scope) else { result.signInRequired = true; return result }
        let captureID = UUID()
        var seen = Set<String>()
        for item in items {
            if result.savedCount >= InboxShareCapture.maxItems { result.skipped += 1; continue }
            do {
                switch item {
                case .link(let url):
                    let link = url.absoluteString
                    guard seen.insert(link).inserted else { continue }
                    result.saved.append(try outbox.enqueueURL(link, scope: scope, captureID: captureID, channel: Self.channel).id)
                case .text(let raw):
                    let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !text.isEmpty else { result.unsupported += 1; continue }
                    guard seen.insert(text).inserted else { continue }
                    if !text.contains(where: \.isWhitespace), let url = URL(string: text),
                       ["http", "https"].contains(url.scheme?.lowercased()) {
                        result.saved.append(try outbox.enqueueURL(text, scope: scope, captureID: captureID, channel: Self.channel).id)
                    } else {
                        let clipped = String(text.prefix(InboxShareCapture.maxTextCharacters))
                        result.saved.append(try outbox.enqueueText(clipped, scope: scope, captureID: captureID, channel: Self.channel).id)
                    }
                case .file(let url, let name, let type):
                    if let match = Self.fileTypes.first(where: { type?.conforms(to: $0.type) == true }) {
                        // DV-03: the same rule as the share extension. The app (this process) reads a held file before it sends it.
                        let sidecar = InboxShareSidecar.plan(for: url, mime: match.mime)
                        result.saved.append(try outbox.enqueueFile(copying: url, name: name ?? url.lastPathComponent, mimeType: match.mime,
                                                                   scope: scope, captureID: captureID, channel: Self.channel,
                                                                   sidecar: sidecar.text, pages: sidecar.pages, holdForText: sidecar.hold).id)
                    } else if type?.conforms(to: .plainText) == true {
                        result.saved.append(try outbox.enqueueFile(copying: url, name: name ?? url.lastPathComponent, mimeType: "text/plain",
                                                                   scope: scope, captureID: captureID, channel: Self.channel).id)
                    } else {
                        result.unsupported += 1
                    }
                }
            } catch {
                switch error as? InboxOutboxError {
                case .tooLarge: result.tooLarge += 1
                case .invalidInput: result.unsupported += 1
                default: result.failed += 1
                }
            }
        }
        return result
    }
}

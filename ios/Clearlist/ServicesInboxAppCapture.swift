//
//  ServicesInboxAppCapture.swift
//  Clearlist
//
//  What the in-app "Add" entry (Files, Photos, the document scanner) puts into the Smart Inbox (S2-07):
//  the same App Group outbox and upload path as the share extension and the intents, with the contract's
//  `ios_app` channel. Each PDF or image is read on the device first (`InboxOCR`) and enqueued with the text as
//  its sidecar; if the read fails or times out the file goes without one. No category or destination is asked.
//  The result says "Saved on device" and nothing more: a server receipt arrives later through the reconcile.
//  Nothing is logged: no names, URLs or text.
//

import Foundation
import UniformTypeIdentifiers

nonisolated struct InboxAppCapture: Sendable {
    /// The contract's public channel for captures made inside the app.
    static let channel = "ios_app"

    var outbox: InboxOutbox?
    var scope: @Sendable () -> String?
    var smartFilingEnabled: @Sendable () -> Bool = { InboxSmartFiling.isEnabled }
    /// The device's text for a file. Replaceable so tests need no Vision.
    var reader: @Sendable (URL, String) async -> InboxOCRResult = { await InboxOCR.read($0, mime: $1) }

    private static let fileTypes: [(type: UTType, mime: String)] = [
        (.pdf, "application/pdf"), (.png, "image/png"), (.jpeg, "image/jpeg"), (.heic, "image/heic"), (.heif, "image/heif"),
    ]

    /// Files one at a time (each streamed, each read for text), all in one capture. Stops early when cancelled.
    func save(_ items: [InboxIntentItem]) async -> InboxIntentResult {
        var result = InboxIntentResult()
        guard smartFilingEnabled() else { result.smartFilingOff = true; return result }
        guard let outbox, let scope = scope() else { result.unavailable = true; return result }
        let captureID = UUID()
        for item in items {
            if Task.isCancelled { result.skipped += 1; continue }
            if result.savedCount >= InboxShareCapture.maxItems { result.skipped += 1; continue }
            guard case .file(let url, let name, let type) = item,
                  let match = Self.fileTypes.first(where: { type?.conforms(to: $0.type) == true })
            else { result.unsupported += 1; continue }
            let sidecar = await reader(url, match.mime)
            do {
                let saved = try outbox.enqueueFile(copying: url, name: name ?? url.lastPathComponent, mimeType: match.mime,
                                                   scope: scope, captureID: captureID, channel: Self.channel,
                                                   sidecar: sidecar.text, pages: sidecar.pages)
                result.saved.append(saved.id)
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

/// The camera request the "Scan with ClearList" intent leaves (`clearlist.inbox.captureRequest=camera`).
nonisolated enum InboxCaptureRequest {
    /// True once for a pending camera request; the key is always cleared, so one request opens the scanner once.
    static func consumeCamera(_ defaults: UserDefaults = .standard) -> Bool {
        guard let value = defaults.string(forKey: InboxIntentRequest.captureKey) else { return false }
        defaults.removeObject(forKey: InboxIntentRequest.captureKey)
        return value == InboxIntentRequest.cameraValue
    }
}

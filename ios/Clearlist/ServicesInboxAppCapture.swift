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

/// The temporary copies the in-app capture makes (a picked photo, a scanned page) before the outbox takes its own copy.
nonisolated enum InboxCaptureTemp {
    static let prefixes = ["inbox-photo-", "inbox-scan-"]

    /// The file's size in bytes, or nil when it can't be read.
    static func size(of url: URL) -> Int64? {
        (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize.map(Int64.init)
    }

    /// Over what the outbox takes (10 MB): known before anything is copied, read or written (S2-22, P1-L6).
    static func isTooLarge(_ url: URL) -> Bool { (size(of: url) ?? 0) > InboxOutbox.maxFileBytes }

    /// Stops the system's default protection class from leaving a person's document readable while the phone is locked.
    static func protect(_ url: URL) {
        try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
    }

    /// At launch no capture is running, so every leftover copy (a crash, a kill, an early return of an older build) goes.
    static func sweep(in directory: URL = FileManager.default.temporaryDirectory) {
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: directory.path) else { return }
        for name in names where prefixes.contains(where: name.hasPrefix) {
            try? FileManager.default.removeItem(at: directory.appendingPathComponent(name))
        }
    }
}

nonisolated struct InboxAppCapture: Sendable {
    /// The contract's public channel for captures made inside the app.
    static let channel = "ios_app"

    var outbox: InboxOutbox?
    var scope: @Sendable () -> String?
    var smartFilingEnabled: @Sendable () -> Bool = { InboxSmartFiling.isEnabled }
    /// The device's text for a file. Replaceable so tests need no Vision.
    var reader: @Sendable (URL, String) async -> InboxOCRResult = { await InboxOCR.read($0, mime: $1, codes: V2Flags.shell(), blocks: InboxOCR.inBlocks) }
    /// The list the capture was started from (V2).
    var origin: InboxOrigin?
    /// Chosen beforehand when something is kept beside the capture (where its photo was taken).
    var captureID: UUID?
    /// The words read from each file, for what is kept beside the capture.
    var onRead: (@Sendable (String) -> Void)?

    private static let fileTypes: [(type: UTType, mime: String)] = [
        (.pdf, "application/pdf"), (.png, "image/png"), (.jpeg, "image/jpeg"), (.heic, "image/heic"), (.heif, "image/heif"),
    ]

    /// Files one at a time (each streamed, each read for text), all in one capture. Stops early when cancelled.
    func save(_ items: [InboxIntentItem]) async -> InboxIntentResult {
        var result = InboxIntentResult()
        guard smartFilingEnabled() else { result.smartFilingOff = true; return result }
        guard let outbox, let scope = scope() else { result.unavailable = true; return result }
        guard !InboxOutbox.isGuest(scope) else { result.signInRequired = true; return result }
        let captureID = self.captureID ?? UUID()
        for item in items {
            if Task.isCancelled { result.skipped += 1; continue }
            if result.savedCount >= InboxShareCapture.maxItems { result.skipped += 1; continue }
            guard case .file(let url, let name, let type) = item,
                  let match = Self.fileTypes.first(where: { type?.conforms(to: $0.type) == true })
            else { result.unsupported += 1; continue }
            // The size is checked before the text is read: a file the outbox would refuse isn't worth reading.
            if InboxCaptureTemp.isTooLarge(url) { result.tooLarge += 1; continue }
            let sidecar = await reader(url, match.mime)
            if let text = sidecar.text { onRead?(text) }
            do {
                let saved = try outbox.enqueueFile(copying: url, name: name ?? url.lastPathComponent, mimeType: match.mime,
                                                   scope: scope, captureID: captureID, channel: Self.channel,
                                                   sidecar: sidecar.text, pages: sidecar.pages, origin: origin)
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

    /// What was pasted: a web address or some text, on the same terms as a file (V2).
    func savePasted(_ text: String) -> InboxIntentResult {
        var result = InboxIntentResult()
        guard smartFilingEnabled() else { result.smartFilingOff = true; return result }
        guard let outbox, let scope = scope() else { result.unavailable = true; return result }
        guard !InboxOutbox.isGuest(scope) else { result.signInRequired = true; return result }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        do {
            // One word that is a web address is a link.
            if !trimmed.contains(where: \.isWhitespace), let url = URL(string: trimmed), ["http", "https"].contains(url.scheme?.lowercased()) {
                result.saved.append(try outbox.enqueueURL(trimmed, scope: scope, captureID: UUID(), channel: Self.channel, origin: origin).id)
            } else {
                result.saved.append(try outbox.enqueueText(trimmed, scope: scope, captureID: UUID(), channel: Self.channel, origin: origin).id)
            }
        } catch {
            switch error as? InboxOutboxError {
            case .tooLarge: result.tooLarge += 1
            default: result.failed += 1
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

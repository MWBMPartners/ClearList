//
//  ServicesInboxSidecarBackfill.swift
//  Clearlist
//
//  GDPR sweep DV-03 (finding DEV-14). The share extension and the intents save images and scanned PDFs without the
//  device's text, because Vision doesn't fit the extension's memory limit. Those files are held in the outbox. Here the
//  app, which has the memory, reads each one with `InboxOCR` (Vision, accurate) exactly as an `ios_app` capture does,
//  stores the text as the file's sidecar (the same 40 KB format) and lets it go. It is compiled into the extensions only because the uploader names it; they never run it.
//  A file the phone can read no text from is released as it is: that is the only case where its bytes are sent.
//  Nothing is logged: no names, text or URLs.
//

import Foundation

nonisolated enum InboxSidecarBackfill {
    /// Reads every held file of `scope`, one at a time. `reader` is replaceable so tests need no Vision.
    static func run(outbox: InboxOutbox, scope: String,
                    reader: @Sendable (URL, String) async -> InboxOCRResult = { await InboxOCR.read($0, mime: $1, blocks: InboxOCR.inBlocks) }) async {
        guard let held = try? outbox.heldItems(scope: scope) else { return }
        for item in held {
            if Task.isCancelled { return }
            guard let payload = outbox.payloadURL(for: item) else { continue }
            let result = await reader(payload, InboxLimits.normalizeMime(item.mimeType))
            // A cancelled read gives nothing: leave the file held for the next time rather than send it unread.
            if Task.isCancelled { return }
            try? outbox.attachSidecar(result.text, pages: result.pages ?? item.pages, to: item.id, scope: scope)
        }
    }
}

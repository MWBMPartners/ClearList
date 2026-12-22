//
//  ServicesInboxShareCapture.swift
//  Clearlist
//
//  Reads what a share carries (every `NSExtensionItem`, every attachment) into the Smart
//  Inbox outbox. Shared with the share extension, so Foundation and UniformTypeIdentifiers
//  only. Memory and time are bounded:
//  - attachments are handled one at a time, files are copied by streaming
//    (`loadFileRepresentation`, then `InboxOutbox.enqueueFile(copying:)`), never loaded whole;
//  - at most `maxItems` items are saved from one share, each provider gets `providerTimeout`,
//    and the whole read stops at `deadline`.
//  Nothing is logged: no names, URLs or text.
//

import Foundation
import os
import PDFKit
import UniformTypeIdentifiers

/// What one `NSExtensionItem` offers, as plain values.
nonisolated struct InboxShareInput: @unchecked Sendable {
    let providers: [NSItemProvider]
    let title: String?
}

nonisolated struct InboxShareReport: Equatable, Sendable {
    var saved: [UUID] = []
    /// Attachments of a type the inbox doesn't take (GIF, video, Office files ...).
    var unsupported = 0
    var tooLarge = 0
    /// Past the item cap, the deadline, or a provider that never answered.
    var skipped = 0
    var failed = 0

    var savedCount: Int { saved.count }
    var hasProblems: Bool { unsupported + tooLarge + skipped + failed > 0 }
}

/// The text layer of a PDF, read by PDFKit (cheap: no rendering, one page at a time). Shared by the app's reader and the
/// share extension, which has no room for Vision (DV-03). The text counts only when it is enough and mostly letters and
/// digits (`BookingPDFText.isUsable`): a scan, a stamp or a garbled layer gives nil and goes to OCR instead.
nonisolated enum InboxPDFTextLayer {
    /// PDF pages read for text, one at a time.
    static let maxPages = 40

    struct Reading: Equatable, Sendable {
        var text: String?
        /// Pages in the PDF, when it could be opened.
        var pages: Int?
    }

    static func read(_ url: URL) -> Reading {
        guard let document = PDFDocument(url: url), !document.isLocked else { return Reading() }
        let pages = document.pageCount
        var collected = ""
        var scalars = 0
        for index in 0..<min(pages, maxPages) {
            if Task.isCancelled { return Reading(pages: pages) }
            let chunk: String? = autoreleasepool { document.page(at: index)?.string }
            if let chunk, !chunk.isEmpty {
                collected += chunk + "\n"
                scalars += chunk.unicodeScalars.count
            }
            if scalars > InboxTextSidecar.maxCharacters { break }
        }
        let usable = BookingPDFText.isUsable(collected)
        return Reading(text: usable ? InboxTextSidecar.bounded(collected) : nil, pages: pages > 0 ? pages : nil)
    }
}

/// What the share extension does with a file it saves, since it can't run Vision inside its memory limit (DV-03).
/// A PDF with a usable text layer gets its text as the sidecar, as an `ios_app` capture does. An image, or a PDF with no
/// usable layer, is held: the app reads it with Vision before it sends it (`InboxSidecarBackfill`).
nonisolated enum InboxShareSidecar {
    struct Plan: Equatable, Sendable {
        var text: String?
        var pages: Int?
        var hold: Bool
    }

    /// `layer` is nil for an image.
    static func plan(mime: String, layer: InboxPDFTextLayer.Reading?) -> Plan {
        guard mime == "application/pdf", let layer else { return Plan(text: nil, pages: nil, hold: mime.hasPrefix("image/")) }
        return Plan(text: layer.text, pages: layer.pages, hold: layer.text == nil)
    }

    /// A photo is read here when there is room (`InboxReadPolicy`): its text becomes the sidecar and the upload can start at
    /// once. With too little memory, a failed or slow reading, it is held for the app. A PDF: the text layer, else held.
    static func plan(for url: URL, mime: String,
                     headroom: () -> Int? = { Int(os_proc_available_memory()) },
                     imageReader: (URL) -> String? = { InboxOCR.recognizeForExtension(imageAt: $0, blocks: InboxOCR.inBlocks) },
                     now: () -> Date = Date.init) -> Plan {
        guard mime.hasPrefix("image/") else {
            return plan(mime: mime, layer: mime == "application/pdf" ? InboxPDFTextLayer.read(url) : nil)
        }
        guard InboxReadPolicy.shouldRead(headroom: headroom()) else { return Plan(text: nil, pages: nil, hold: true) }
        let started = now()
        let text = imageReader(url)
        guard InboxReadPolicy.canSend(text: text, elapsed: now().timeIntervalSince(started)) else {
            return Plan(text: nil, pages: nil, hold: true)
        }
        return Plan(text: text, pages: nil, hold: false)
    }
}

nonisolated struct InboxShareCapture: Sendable {
    /// One share makes one capture of at most this many items (the contract's per-request cap).
    static let maxItems = InboxLimits.maxItems
    /// Attachments looked at, saved or not.
    static let maxProviders = 30
    /// A share's text and URL are 100,000 characters at most, like the contract's text item.
    static let maxTextCharacters = InboxLimits.maxTextCharacters
    static let providerTimeout: TimeInterval = 15
    static let deadline: TimeInterval = 25

    let outbox: InboxOutbox
    let scope: String
    var channel = "ios_share"
    var captureID = UUID()

    /// The image and document types the server takes, most specific first, and their MIME types.
    private static let fileTypes: [(type: UTType, mime: String)] = [
        (.pdf, "application/pdf"), (.png, "image/png"), (.jpeg, "image/jpeg"), (.heic, "image/heic"), (.heif, "image/heif"),
    ]

    func capture(_ inputs: [InboxShareInput]) async -> InboxShareReport {
        var report = InboxShareReport()
        let started = Date()
        var seenText = Set<String>()
        var examined = 0
        let all = inputs.flatMap { input in input.providers.map { (provider: $0, title: input.title) } }
        for entry in all {
            examined += 1
            if examined > Self.maxProviders || report.savedCount >= Self.maxItems || Date().timeIntervalSince(started) > Self.deadline {
                report.skipped += 1
                continue
            }
            let remaining = max(1, min(Self.providerTimeout, Self.deadline - Date().timeIntervalSince(started)))
            switch await save(entry.provider, title: entry.title, seenText: &seenText, timeout: remaining) {
            case .saved(let id): report.saved.append(id)
            case .duplicate: break
            case .unsupported: report.unsupported += 1
            case .tooLarge: report.tooLarge += 1
            case .timedOut: report.skipped += 1
            case .failed: report.failed += 1
            }
        }
        return report
    }

    // MARK: One attachment

    enum Outcome: Equatable, Sendable { case saved(UUID), duplicate, unsupported, tooLarge, timedOut, failed }

    private func save(_ provider: NSItemProvider, title: String?, seenText: inout Set<String>, timeout: TimeInterval) async -> Outcome {
        // A file the server takes: a PDF, or an image (a photo or a screenshot).
        if let match = Self.fileTypes.first(where: { provider.hasItemConformingToTypeIdentifier($0.type.identifier) }) {
            return await copyFile(provider, type: match.type, mime: match.mime, timeout: timeout)
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) { return .unsupported }
        // A link (not a file URL), then text.
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
           !provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            let value = await load(provider, type: .url, timeout: timeout)
            switch value {
            case .some(.url(let url)): return saveLink(url.absoluteString, title: title, seenText: &seenText)
            case .some(.text(let text)): return saveLink(text, title: title, seenText: &seenText)
            case .some(.saved(let outcome)): return outcome
            case .none: return .timedOut
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            let value = await load(provider, type: .plainText, timeout: timeout)
            switch value {
            case .some(.text(let text)): return saveText(text, title: title, seenText: &seenText)
            case .some(.url(let url)): return saveLink(url.absoluteString, title: title, seenText: &seenText)
            case .some(.saved(let outcome)): return outcome
            case .none: return .timedOut
            }
        }
        return .unsupported
    }

    private func saveLink(_ text: String, title: String?, seenText: inout Set<String>) -> Outcome {
        let link = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard seenText.insert(link).inserted else { return .duplicate }
        do {
            let item = try outbox.enqueueURL(link, scope: scope, captureID: captureID, title: title.flatMap(Self.clip), channel: channel)
            return .saved(item.id)
        } catch { return Self.outcome(for: error) }
    }

    private func saveText(_ text: String, title: String?, seenText: inout Set<String>) -> Outcome {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .unsupported }
        // Text that is just a web link is a link item.
        if !trimmed.contains(where: \.isWhitespace), let url = URL(string: trimmed),
           ["http", "https"].contains(url.scheme?.lowercased()) {
            return saveLink(trimmed, title: title, seenText: &seenText)
        }
        guard seenText.insert(trimmed).inserted else { return .duplicate }
        do {
            let item = try outbox.enqueueText(String(trimmed.prefix(Self.maxTextCharacters)), scope: scope,
                                              captureID: captureID, title: title.flatMap(Self.clip), channel: channel)
            return .saved(item.id)
        } catch { return Self.outcome(for: error) }
    }

    private static func clip(_ title: String) -> String? {
        let clipped = String(title.prefix(500)).trimmingCharacters(in: .whitespacesAndNewlines)
        return clipped.isEmpty ? nil : clipped
    }

    private static func outcome(for error: Error) -> Outcome {
        switch error as? InboxOutboxError {
        case .tooLarge: return .tooLarge
        case .invalidInput: return .unsupported
        default: return .failed
        }
    }

    // MARK: Loading

    /// What `loadItem` gave back, or the outcome of a file it already copied.
    private enum Loaded: Sendable {
        case url(URL)
        case text(String)
        case saved(Outcome)
    }

    /// The temporary file the provider lends is only valid inside the callback, so the copy
    /// happens there, in chunks. Exactly one result is delivered, even if the provider is slow.
    private func copyFile(_ provider: NSItemProvider, type: UTType, mime: String, timeout: TimeInterval) async -> Outcome {
        let name = provider.suggestedName
        let outbox = outbox, scope = scope, captureID = captureID, channel = channel
        let result: Outcome? = await OneShot.run(timeout: timeout) { finish in
            _ = provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, _ in
                guard let url else { finish(.failed); return }
                let fileName = Self.fileName(suggested: name, source: url, type: type)
                do {
                    let sidecar = InboxShareSidecar.plan(for: url, mime: mime)
                    let item = try outbox.enqueueFile(copying: url, name: fileName, mimeType: mime, scope: scope,
                                                      captureID: captureID, channel: channel, sidecar: sidecar.text,
                                                      pages: sidecar.pages, holdForText: sidecar.hold)
                    finish(.saved(item.id))
                } catch { finish(Self.outcome(for: error)) }
            }
        }
        return result ?? .timedOut
    }

    /// A link or text. A file URL (a text file from Files) is copied inside the callback, as a `text/plain` file.
    private func load(_ provider: NSItemProvider, type: UTType, timeout: TimeInterval) async -> Loaded? {
        let outbox = outbox, scope = scope, captureID = captureID, channel = channel
        return await OneShot.run(timeout: timeout) { (finish: @escaping @Sendable (Loaded) -> Void) in
            provider.loadItem(forTypeIdentifier: type.identifier, options: nil) { value, _ in
                switch value {
                case let url as URL where url.isFileURL:
                    let scoped = url.startAccessingSecurityScopedResource()
                    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    do {
                        let item = try outbox.enqueueFile(copying: url, name: url.lastPathComponent, mimeType: "text/plain",
                                                          scope: scope, captureID: captureID, channel: channel)
                        finish(.saved(.saved(item.id)))
                    } catch { finish(.saved(Self.outcome(for: error))) }
                case let url as URL: finish(.url(url))
                case let string as String: finish(.text(string))
                case let attributed as NSAttributedString: finish(.text(attributed.string))
                case let data as Data:
                    if type == .url, let url = URL(dataRepresentation: data, relativeTo: nil) { finish(.url(url)) }
                    else if let text = String(data: data.prefix(InboxOutbox.maxTextBytes), encoding: .utf8) { finish(.text(text)) }
                    else { finish(.saved(.failed)) }
                default: finish(.saved(.unsupported))
                }
            }
        }
    }

    private static func fileName(suggested: String?, source: URL, type: UTType) -> String {
        let base = (suggested?.isEmpty == false ? suggested : nil) ?? source.lastPathComponent
        if URL(fileURLWithPath: base).pathExtension.isEmpty, let ext = type.preferredFilenameExtension { return "\(base).\(ext)" }
        return base
    }
}

/// Delivers the first of: the callback's value, or `nil` after `timeout`.
nonisolated enum OneShot {
    private final class Box<T: Sendable>: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<T?, Never>?
        init(_ continuation: CheckedContinuation<T?, Never>) { self.continuation = continuation }
        func finish(_ value: T?) {
            lock.lock()
            let pending = continuation
            continuation = nil
            lock.unlock()
            pending?.resume(returning: value)
        }
    }

    static func run<T: Sendable>(timeout: TimeInterval, _ start: @escaping (@escaping @Sendable (T) -> Void) -> Void) async -> T? {
        await withCheckedContinuation { (continuation: CheckedContinuation<T?, Never>) in
            let box = Box(continuation)
            DispatchQueue.global().asyncAfter(deadline: .now() + timeout) { box.finish(nil) }
            start { box.finish($0) }
        }
    }
}

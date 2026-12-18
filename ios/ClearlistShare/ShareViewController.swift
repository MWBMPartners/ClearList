//
//  ShareViewController.swift
//  ClearlistShare
//
//  UIViewController entry point for the Share Extension.
//  Wraps ShareView (SwiftUI) using a hosting controller.
//

#if canImport(UIKit) && !os(watchOS)
import UIKit
import SwiftUI
import UniformTypeIdentifiers

@MainActor
final class ShareViewController: UIViewController {

    override func viewDidLoad() {
        super.viewDidLoad()

        // Smart filing on: persist everything, confirm briefly, no prompt (Smart Inbox, S1-10).
        // Off, or no active account: today's flows below, unchanged.
        if InboxSmartFiling.isEnabled, let scope = try? AppGroupService.activeAccountScope(), !InboxOutbox.isGuest(scope),
           let outbox = InboxOutbox.appGroup() {
            let inputs = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).map {
                InboxShareInput(providers: $0.attachments ?? [], title: $0.attributedTitle?.string ?? $0.attributedContentText?.string)
            }
            runSmartInbox(inputs: inputs, scope: scope, outbox: outbox)
            return
        }

        // Read the shared URL / text with structured async loading on the main actor:
        // each provider's callback hands back one plain value, and nothing is shared
        // between callbacks or mutated off the main actor.
        let item = extensionContext?.inputItems.first as? NSExtensionItem
        let title = item?.attributedTitle?.string ?? item?.attributedContentText?.string
        let providers = item?.attachments ?? []
        // The activation rule also takes images now. Without smart filing there is nowhere to put one.
        let legacyTypes: [UTType] = [.pdf, .url, .plainText]
        let hasLegacyContent = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).contains { item in
            (item.attachments ?? []).contains { provider in legacyTypes.contains { provider.hasItemConformingToTypeIdentifier($0.identifier) } }
        }
        if !hasLegacyContent {
            let model = SmartInboxShareModel()
            // Smart filing is on but there is no account to send to (guest mode): say so, never "off" (P1-L16).
            if InboxSmartFiling.isEnabled { model.showSignInRequired() } else { model.showOff() }
            embed(SmartInboxSaveView(model: model, onDone: { [weak self] in self?.finishSmartInbox(saved: false) }))
            return
        }
        Task { [weak self] in
            let content = await SharedContent.load(from: providers, title: title)
            // The host may have dismissed the sheet while the attachment loaded.
            guard let self else { return }
            presentShareView(pageTitle: content.title, pageURL: content.url, booking: content.booking)
        }
    }

    // MARK: - Smart Inbox

    /// Saves every attachment to the outbox (streamed, bounded), starts the background upload when a capture
    /// key exists, then shows "Saved on Device" and finishes. `completeRequest` runs only after the outbox write,
    /// and the main app is never launched: the background session carries the upload on.
    private func runSmartInbox(inputs: [InboxShareInput], scope: String, outbox: InboxOutbox) {
        let model = SmartInboxShareModel()
        embed(SmartInboxSaveView(model: model, onDone: { [weak self] in
            self?.finishSmartInbox(saved: model.savedCount > 0)
        }))
        Task { [weak self] in
            let report = await InboxShareCapture(outbox: outbox, scope: scope).capture(inputs)
            if report.savedCount > 0 {
                model.finish(report)
                // Start the upload now if this device has a capture key; otherwise the app sends on its next open.
                await InboxUploader.background(identifier: InboxUploader.extensionIdentifier(), outbox: outbox)?.drain(scope: scope)
                // Brief confirmation, no prompt; a problem with some items stays until dismissed.
                if !report.hasProblems {
                    try? await Task.sleep(for: .seconds(1.2))
                    self?.finishSmartInbox(saved: true)
                }
            } else {
                model.finish(report)
            }
        }
    }

    private func finishSmartInbox(saved: Bool) {
        if saved { extensionContext?.completeRequest(returningItems: nil) }
        else { extensionContext?.cancelRequest(withError: ShareError.cancelled) }
    }

    // MARK: - SwiftUI Presentation

    private func presentShareView(pageTitle: String?, pageURL: URL?, booking: SharedBooking) {
        let shareView = ShareView(
            pageTitle:  pageTitle ?? "",
            pageURL:    pageURL,
            booking:    booking,
            onComplete: { [weak self] in
                self?.extensionContext?.completeRequest(returningItems: nil)
            },
            onCancel: { [weak self] in
                self?.extensionContext?.cancelRequest(withError: ShareError.cancelled)
            }
        )

        embed(shareView)
    }

    private func embed<Content: View>(_ rootView: Content) {
        let host = UIHostingController(rootView: rootView)
        host.view.translatesAutoresizingMaskIntoConstraints = false

        addChild(host)
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        host.didMove(toParent: self)
    }
}

// MARK: - Shared content

/// The page title and URL a share carries.
struct SharedContent: Sendable {
    var title: String?
    var url: URL?
    /// What "Import into a Trip" would queue (M9b §1.12).
    var booking = SharedBooking()

    /// Shared text is capped: an enormous paste would otherwise become thousands of
    /// editable rows and push the extension past its memory limit.
    static let maxTextLength = 20_000

    /// A URL attachment first; else plain text (also the title when the item has none),
    /// which may itself be a URL.
    static func load(from providers: [NSItemProvider], title: String?) async -> SharedContent {
        // A PDF first: it is copied into the app group for the app to read (the file the sheet lends is temporary).
        if let provider = providers.first(where: { $0.hasItemConformingToTypeIdentifier(UTType.pdf.identifier) }) {
            let pdf = await copyPDF(provider)
            return SharedContent(title: pdf.name, url: nil, booking: SharedBooking(pdfFile: pdf.file, pdfName: pdf.name, pdfTooLarge: pdf.tooLarge))
        }
        if let provider = providers.first(where: { $0.hasItemConformingToTypeIdentifier(UTType.url.identifier) }) {
            let loaded = await loadValue(provider, type: .url)
            return SharedContent(title: title, url: loaded.url)
        }
        if let provider = providers.first(where: { $0.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) }) {
            let loaded = await loadValue(provider, type: .plainText)
            return SharedContent(title: title ?? loaded.text ?? "", url: loaded.url, booking: SharedBooking(text: loaded.rawText))
        }
        return SharedContent(title: nil, url: nil)
    }

    /// One provider value as Sendable data. NSItemProvider calls its completion exactly
    /// once, on a queue of its own; the continuation resumes there with a plain value.
    private static func loadValue(_ provider: NSItemProvider, type: UTType) async -> LoadedValue {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: type.identifier, options: nil) { value, _ in
                continuation.resume(returning: LoadedValue(value, isURL: type == .url))
            }
        }
    }

    /// A shared PDF copied into `AppGroupService.bookingInboxDirectory` inside the provider's callback.
    private static func copyPDF(_ provider: NSItemProvider) async -> (file: String?, name: String?, tooLarge: Bool) {
        let suggested = provider.suggestedName
        return await withCheckedContinuation { continuation in
            _ = provider.loadFileRepresentation(forTypeIdentifier: UTType.pdf.identifier) { url, _ in
                guard let url, let directory = AppGroupService.bookingInboxDirectory else {
                    continuation.resume(returning: (nil, suggested, false))
                    return
                }
                let name = suggested ?? url.lastPathComponent
                switch BookingInbox.copyPDF(from: url, into: directory) {
                case .copied(let file): continuation.resume(returning: (file, name, false))
                case .tooLarge: continuation.resume(returning: (nil, name, true))
                case .failed: continuation.resume(returning: (nil, name, false))
                }
            }
        }
    }

    private struct LoadedValue: Sendable {
        var url: URL?
        var text: String?
        /// The shared text before the item form's cap (bookings are cut by `BookingInbox.prepare` instead).
        var rawText: String?

        init(_ value: Any?, isURL: Bool) {
            switch value {
            case let url as URL:
                self.url = url
                text = url.absoluteString
            case let string as String:
                text = string
            case let attributed as NSAttributedString:
                text = attributed.string
            case let data as Data where isURL:
                url = URL(dataRepresentation: data, relativeTo: nil)
                text = url?.absoluteString
            case let data as Data:
                text = String(data: data, encoding: .utf8)
            default:
                break
            }
            rawText = text.map { String($0.prefix(SharedBooking.maxRawText)) }
            text = text.map { String($0.prefix(SharedContent.maxTextLength)) }
            // Only treat shared plain text as a URL when it's http(s); never let
            // arbitrary text become a javascript:/file:/custom-scheme URL.
            if url == nil, let text,
               let candidate = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
               let scheme = candidate.scheme?.lowercased(), scheme == "https" || scheme == "http" {
                url = candidate
            }
        }
    }
}

/// What a share carries for "Import into a Trip": plain text, or a PDF already copied into the inbox folder.
struct SharedBooking: Sendable {
    /// Text beyond this is cut before preparing (a memory limit for the extension).
    static let maxRawText = 100_000
    var text: String?
    var pdfFile: String?
    var pdfName: String?
    var pdfTooLarge = false

    var isPDF: Bool { pdfFile != nil || pdfTooLarge }
}

private enum ShareError: Error {
    case cancelled
}
#endif

//
//  AppIntentsSaveToClearListIntent.swift
//  Clearlist
//
//  "Save to ClearList" (Smart Inbox, S2-06): files, text and links from Shortcuts, Siri, the Action Button,
//  Back Tap or the Lock Screen (the user wires those up; the app only exposes the intents). It persists to
//  the App Group outbox first, answers "Saved on device", then starts the background upload. It does not
//  open the app. Smart filing off: one line, and an offer to open Settings. Nothing is dropped silently.
//
//  On-screen content: the app offers no on-screen entity a system "Receive What's On Screen" could hand
//  over, so nothing is claimed. The fallback is an explicit screenshot or share into this intent, or the
//  camera intent below. No universal one-gesture access is promised.
//

import AppIntents
import Foundation
import UniformTypeIdentifiers

struct SaveToClearListIntent: AppIntent {
    static let title: LocalizedStringResource = "Save to ClearList"
    static let description = IntentDescription(
        "Save files, photos, text or links to your ClearList inbox. They are stored on this device first, then sent in the background.",
        categoryName: "Inbox"
    )
    static let openAppWhenRun = false

    @Parameter(title: "Files", description: "PDFs, photos or screenshots.",
               supportedContentTypes: [.pdf, .image, .plainText])
    var files: [IntentFile]?

    @Parameter(title: "Text")
    var texts: [String]?

    @Parameter(title: "Links")
    var links: [URL]?

    static var parameterSummary: some ParameterSummary {
        Summary("Save \(\.$files) \(\.$texts) \(\.$links) to ClearList")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let account = try? AppGroupService.activeAccountScope()
        let capture = InboxIntentCapture(outbox: InboxOutbox.appGroup(), scope: { account })
        // Smart filing off: say so before reading any file, offer Settings, drop nothing silently.
        guard capture.smartFilingEnabled() else {
            do {
                try await requestConfirmation(actionName: .go, dialog: IntentDialog(stringLiteral: InboxIntentCapture.smartFilingOffMessage))
                UserDefaults.standard.set(true, forKey: InboxIntentRequest.openSettingsKey)
            } catch {}
            return .result(dialog: IntentDialog(stringLiteral: InboxIntentCapture.smartFilingOffMessage))
        }
        var items: [InboxIntentItem] = []
        var scratch: [URL] = []
        var scoped: [URL] = []
        defer {
            for url in scoped { url.stopAccessingSecurityScopedResource() }
            for url in scratch { try? FileManager.default.removeItem(at: url) }
        }
        var unreadable = 0
        var tooLarge = 0
        for file in files ?? [] {
            if let url = file.fileURL {
                if url.startAccessingSecurityScopedResource() { scoped.append(url) }
                items.append(.file(url, name: file.filename, type: file.type))
            } else {
                // Over 10 MB: refused before anything is written (S2-22, P1-L6).
                let data = file.data
                guard Int64(data.count) <= InboxOutbox.maxFileBytes else { tooLarge += 1; continue }
                let temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "-" + file.filename)
                do {
                    try data.write(to: temp, options: [.atomic, .completeFileProtection])
                    scratch.append(temp)
                    items.append(.file(temp, name: file.filename, type: file.type))
                } catch { unreadable += 1 }
            }
        }
        for text in texts ?? [] { items.append(.text(text)) }
        for link in links ?? [] { items.append(.link(link)) }

        var result = capture.save(items)
        result.failed += unreadable
        result.tooLarge += tooLarge
        if result.savedCount > 0, let scope = account {
            // The outbox write is done; the background session carries the upload on.
            await InboxUploader.app?.drain(scope: scope)
        }
        return .result(dialog: IntentDialog(stringLiteral: result.message))
    }
}

/// Opens ClearList for the camera or scanner capture entry.
/// STUB: S2-07 builds the scanner. Until it reads `InboxIntentRequest.captureKey`, this only opens the app.
struct CaptureWithClearListIntent: AppIntent {
    static let title: LocalizedStringResource = "Scan with ClearList"
    static let description = IntentDescription(
        "Open ClearList's camera to scan a receipt, booking or document into your inbox.",
        categoryName: "Inbox"
    )
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(InboxIntentRequest.cameraValue, forKey: InboxIntentRequest.captureKey)
        return .result()
    }
}

/// Hooks the intents leave for the app (read on foreground, then cleared by the reader).
nonisolated enum InboxIntentRequest {
    /// `cameraValue` asks the app to open the in-app camera or scanner. S2-07 consumes it.
    static let captureKey = "clearlist.inbox.captureRequest"
    static let cameraValue = "camera"
    /// A true value asks the app to open Settings (smart filing off).
    static let openSettingsKey = "clearlist.openSettingsRequest"
}

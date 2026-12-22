//
//  ViewsInboxCapture.swift
//  Clearlist
//
//  The Smart Inbox's in-app capture entry (S2-07): an "Add" menu on the inbox sheet with Files, Photos and
//  the document scanner. No category or destination is asked. Each choice is read on the device, saved to the
//  outbox and the sheet says "Saved on device" (honest: nothing has been sent yet).
//  - Files: `fileImporter` (PDFs and images), each file streamed from its security-scoped URL.
//  - Photos: `PhotosPicker` (the out-of-process picker: no library access is requested); each photo is copied
//    to a temporary file by the system's file representation, never loaded whole.
//  - Scanner: `VNDocumentCameraViewController`; each page becomes one JPEG (at most 10 per capture).
//
//  Identifiers: `inbox-add`, `inbox-add-files`, `inbox-add-photos`, `inbox-add-scan`, `inbox-capture-status`.
//

import PhotosUI
import SwiftUI
import UniformTypeIdentifiers
#if canImport(UIKit)
import UIKit
import VisionKit
#endif

/// Thrown by `InboxPickedPhoto` for a photo over the 10 MB the outbox takes.
struct InboxPhotoTooLarge: Error {}

/// A photo the system picker lends as a file, copied to our own temporary file (the lent one is deleted on return).
struct InboxPickedPhoto: Transferable {
    let url: URL
    let type: UTType

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            let type = UTType(filenameExtension: received.file.pathExtension) ?? .jpeg
            // Too large to save: refused before it is copied (S2-22, P1-L6).
            if InboxCaptureTemp.isTooLarge(received.file) { throw InboxPhotoTooLarge() }
            let copy = FileManager.default.temporaryDirectory
                .appendingPathComponent("inbox-photo-\(UUID().uuidString)")
                .appendingPathExtension(received.file.pathExtension.isEmpty ? "jpg" : received.file.pathExtension)
            try FileManager.default.copyItem(at: received.file, to: copy)
            InboxCaptureTemp.protect(copy)
            return InboxPickedPhoto(url: copy, type: type)
        }
    }
}

@MainActor
@Observable
final class InboxCaptureModel {
    enum State: Equatable { case idle, saving, done(String) }
    private(set) var state: State = .idle
    var showFiles = false
    var showPhotos = false
    var showScanner = false
    /// V2's capture button: the camera was asked for, or Smart filing is off.
    var wantsCamera = false
    var refused = false
    /// Noting where photos are taken was turned on, but the app may not use location.
    var locationRefused = false

    /// Where the next capture is started from (V2); the sheet's own Add has none.
    var origin: InboxOrigin?

    /// Only a server that says `universal` takes an origin; any other refuses the whole envelope.
    private var sentOrigin: InboxOrigin? { origin.flatMap { InboxStore.shared.universal ? $0 : nil } }

    var capture: () -> InboxAppCapture = {
        let account = try? AppGroupService.activeAccountScope()
        return InboxAppCapture(outbox: InboxOutbox.appGroup(), scope: { account })
    }
    private var task: Task<Void, Never>?
    /// The picker's files are still being copied: a second Add waits, and the files that follow are this capture's own.
    private var loading = false

    var isSaving: Bool { state == .saving }

    func cancel() { task?.cancel() }

    /// Marks the capture busy while the picker's files are copied, so a second Add can't start meanwhile and have its
    /// files dropped. False when a capture is already under way (nothing was copied yet, so nothing is left behind).
    func beginLoading() -> Bool {
        guard !isSaving else { return false }
        state = .saving
        loading = true
        return true
    }

    /// Lets go of what a capture that won't run was holding: the security-scoped access and the temporary copies.
    static func release(scoped: [URL], cleanup: [URL]) {
        for url in scoped { url.stopAccessingSecurityScopedResource() }
        for url in cleanup { try? FileManager.default.removeItem(at: url) }
    }

    /// Saves pasted words or a web address (V2).
    func savePasted(_ text: String) {
        guard !isSaving else { return }
        var capture = capture()
        capture.origin = sentOrigin
        let result = capture.savePasted(text)
        state = .done(result.message)
        if result.savedCount > 0, let scope = capture.scope() { Task { await InboxUploader.app?.drain(scope: scope) } }
    }

    /// Says why nothing was captured.
    func report(_ message: String) { if !isSaving { state = .done(message) } }

    /// Takes the confirmation away.
    func dismissStatus() { if !isSaving { state = .idle } }

    /// Saves `items`, then removes `cleanup` (temporary copies) and nudges the upload. Whatever happens, `scoped` and
    /// `cleanup` are released: a save refused because another is running removes its copies at once (P1-L6).
    /// `tooLarge` and `failed` count what the caller already turned away.
    /// `place` is where the photo was taken, when the person lets ClearList note it; it stays on this phone.
    func save(_ items: [InboxIntentItem], scoped: [URL] = [], cleanup: [URL] = [], tooLarge: Int = 0, failed: Int = 0,
              place: CapturedPlace? = nil) {
        guard !isSaving || loading else { Self.release(scoped: scoped, cleanup: cleanup); return }
        loading = false
        state = .saving
        var capture = capture()
        capture.origin = sentOrigin
        let words = CapturedWords()
        if place != nil {
            capture.captureID = UUID()
            capture.onRead = { words.add($0) }
        }
        task = Task { [weak self] in
            var result = await capture.save(items)
            if result.savedCount > 0, let place, let id = capture.captureID, let scope = capture.scope() {
                // Waited for apart, so the confirmation doesn't wait for a position.
                Task { await place.keep(capture: id, lines: words.lines, scope: scope) }
            }
            result.tooLarge += tooLarge
            result.failed += failed
            Self.release(scoped: scoped, cleanup: cleanup)
            if result.savedCount > 0, let scope = capture.scope() { await InboxUploader.app?.drain(scope: scope) }
            self?.state = .done(result.message)
        }
    }
}

/// A position being fetched for the photo just taken.
struct CapturedPlace {
    var takenAt: Date
    var fix: Task<PlaceMatch.Fix?, Never>

    @MainActor func keep(capture: UUID, lines: [String], scope: String, defaults: UserDefaults = .standard) async {
        let taken = Int(takenAt.timeIntervalSince1970)
        guard let fix = await fix.value, CapturePlace.usable(fix, takenAt: taken) else { return }
        CaptureLocationStore(defaults: defaults, scope: scope)
            .add(.init(captureID: capture, fix: fix, takenAt: taken, lines: lines))
    }
}

/// The lines a capture's files were read as, gathered off the main actor.
nonisolated final class CapturedWords: @unchecked Sendable {
    private let lock = NSLock()
    private var read: [String] = []

    func add(_ text: String) {
        lock.withLock { read += text.split(whereSeparator: \.isNewline).map(String.init) }
    }

    var lines: [String] { lock.withLock { read } }
}

/// The "Add" button (a menu) for the toolbar. The pickers it opens are presented by `inboxCapturePresentations`,
/// attached to the sheet's content, because a presentation hung on a toolbar item is unreliable.
struct InboxAddButton: View {
    let model: InboxCaptureModel

    var body: some View {
        Menu {
            Button { model.showFiles = true } label: { Label("Files", systemImage: "folder") }
                .accessibilityIdentifier("inbox-add-files")
            Button { model.showPhotos = true } label: { Label("Photos", systemImage: "photo") }
                .accessibilityIdentifier("inbox-add-photos")
            #if canImport(UIKit)
            if VNDocumentCameraViewController.isSupported {
                Button { model.showScanner = true } label: { Label("Scan Document", systemImage: "doc.viewfinder") }
                    .accessibilityIdentifier("inbox-add-scan")
            }
            #endif
        } label: {
            Label("Add", systemImage: "plus")
        }
        .disabled(model.isSaving)
        .accessibilityIdentifier("inbox-add")
    }
}

/// One honest line while saving and after: "Saved on device", never "sent" or "received".
struct InboxCaptureStatus: View {
    let model: InboxCaptureModel

    var body: some View {
        if model.state != .idle {
            HStack(spacing: 6) {
                if model.isSaving {
                    ProgressView().controlSize(.small)
                    Text("Reading and saving on device…")
                } else if case .done(let message) = model.state {
                    Text(message)
                }
            }
            .appFont(size: 12)
            .foregroundStyle(.secondary)
            .padding(.horizontal)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("inbox-capture-status")
        }
    }
}

extension View {
    /// The Files importer, the Photos picker and the scanner for `model`; opens the scanner for a pending camera request.
    func inboxCapturePresentations(_ model: InboxCaptureModel, launchScanner: Binding<Bool>) -> some View {
        modifier(InboxCapturePresentations(model: model, launchScanner: launchScanner))
    }
}

struct InboxCapturePresentations: ViewModifier {
    @Bindable var model: InboxCaptureModel
    @Binding var launchScanner: Bool
    @State private var photoSelection: [PhotosPickerItem] = []

    func body(content: Content) -> some View {
        content
            .fileImporter(isPresented: $model.showFiles, allowedContentTypes: [.pdf, .image], allowsMultipleSelection: true) { result in
                guard case .success(let urls) = result else { return }
                let picked = Array(urls.prefix(InboxShareCapture.maxItems))
                let scoped = picked.filter { $0.startAccessingSecurityScopedResource() }
                model.save(picked.map { .file($0, name: $0.lastPathComponent, type: UTType(filenameExtension: $0.pathExtension)) },
                           scoped: scoped)
            }
            .photosPicker(isPresented: $model.showPhotos, selection: $photoSelection, maxSelectionCount: InboxShareCapture.maxItems,
                          matching: .images, photoLibrary: .shared())
            .onChange(of: photoSelection) { _, picked in
                guard !picked.isEmpty else { return }
                photoSelection = []
                savePhotos(picked)
            }
            #if canImport(UIKit)
            .fullScreenCover(isPresented: $model.showScanner) {
                InboxDocumentScanner { pages in
                    model.showScanner = false
                    if !pages.isEmpty { saveScan(pages) }
                }
                .ignoresSafeArea()
            }
            #endif
            .onChange(of: launchScanner, initial: true) {
                guard launchScanner else { return }
                launchScanner = false
                #if canImport(UIKit)
                if VNDocumentCameraViewController.isSupported { model.showScanner = true } else { model.showPhotos = true }
                #else
                model.showPhotos = true
                #endif
            }
    }

    private func savePhotos(_ picked: [PhotosPickerItem]) {
        guard model.beginLoading() else { return }
        Task {
            var items: [InboxIntentItem] = []
            var temps: [URL] = []
            var tooLarge = 0, failed = 0
            for item in picked {
                do {
                    if let photo = try await item.loadTransferable(type: InboxPickedPhoto.self) {
                        temps.append(photo.url)
                        items.append(.file(photo.url, name: photo.url.lastPathComponent, type: photo.type))
                    } else { failed += 1 }
                } catch is InboxPhotoTooLarge { tooLarge += 1 }
                catch { failed += 1 }
            }
            model.save(items, cleanup: temps, tooLarge: tooLarge, failed: failed)
        }
    }

    #if canImport(UIKit)
    /// One JPEG per page (the first 10), each written to a temporary file so the save streams it.
    private func saveScan(_ pages: [UIImage]) {
        var items: [InboxIntentItem] = []
        var temps: [URL] = []
        for (index, page) in pages.prefix(InboxShareCapture.maxItems).enumerated() {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-scan-\(UUID().uuidString).jpg")
            let longest = max(page.size.width, page.size.height) * page.scale
            let scaled = longest > 2600 ? page.preparingThumbnail(of: CGSize(width: page.size.width * 2600 / longest,
                                                                             height: page.size.height * 2600 / longest)) ?? page : page
            guard let data = scaled.jpegData(compressionQuality: 0.7), (try? data.write(to: url, options: [.atomic, .completeFileProtection])) != nil
            else { continue }
            temps.append(url)
            items.append(.file(url, name: "Scan \(index + 1).jpg", type: .jpeg))
        }
        model.save(items, cleanup: temps)
    }
    #endif
}

#if canImport(UIKit)
/// `VNDocumentCameraViewController`: hands back the scanned pages once, then the caller dismisses it.
struct InboxDocumentScanner: UIViewControllerRepresentable {
    let onFinish: ([UIImage]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> VNDocumentCameraViewController {
        let controller = VNDocumentCameraViewController()
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: VNDocumentCameraViewController, context: Context) {}

    final class Coordinator: NSObject, VNDocumentCameraViewControllerDelegate {
        let onFinish: ([UIImage]) -> Void
        init(onFinish: @escaping ([UIImage]) -> Void) { self.onFinish = onFinish }

        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFinishWith scan: VNDocumentCameraScan) {
            // Only the pages that will be kept are turned into images (the capture takes 10 at most).
            onFinish((0..<min(scan.pageCount, InboxShareCapture.maxItems)).map { scan.imageOfPage(at: $0) })
        }
        func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) { onFinish([]) }
        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: Error) { onFinish([]) }
    }
}
#endif

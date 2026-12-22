//
//  ViewsSmartCapture.swift
//  Clearlist
//
//  ClearList V2 (A12, UNI-01): one button to add from the camera, the photo library, a file, the document scanner or
//  the clipboard, with no type to choose first. It goes through the Smart Inbox's own capture (`InboxCaptureModel`),
//  says so once, and leaves the person where they were. Started on a list, project or trip, the capture says so
//  (`InboxOrigin`). Only shown with V2 on. Words are OWNER REVIEW.
//
//  "File by Hand" makes an ordinary item from something still waiting on this device, for when it can't be sent or read.
//
//  Identifiers: `capture-add`, `capture-camera`, `capture-library`, `capture-files`, `capture-scan`, `capture-paste`,
//  `capture-status`, `capture-status-close`, `file-by-hand-name`, `file-by-hand-list`, `file-by-hand-save`.
//

import SwiftData
import SwiftUI
import UniformTypeIdentifiers
#if canImport(UIKit)
import UIKit
import VisionKit
#endif

extension InboxOrigin {
    /// Where a capture started on `list` came from. A stop is its trip.
    init(_ list: ClearList) {
        let kind = list.isItinerary || list.isStop ? "trip" : list.isGroup ? "group" : list.isProject ? "project" : "list"
        self.init(kind: kind, id: list.treeRootID.uuidString.lowercased())
    }

    /// "Add from Photo or File" on an item: what is read is details for it (§19.6).
    init(_ item: ListItem) { self.init(kind: "item", id: item.id.uuidString.lowercased()) }
}

/// The capture button and what it opens. It stands alone: attach `smartCapture` to the screen it is on.
struct SmartCaptureButton: View {
    let model: InboxCaptureModel
    var origin: InboxOrigin? = nil
    /// Words beside the icon, for a row in a page.
    var titled = false

    @AppStorage(CaptureLocationStore.settingKey) private var notesPlace = false

    var body: some View {
        let theme = Theme.current
        Menu {
            #if canImport(UIKit)
            if UIImagePickerController.isSourceTypeAvailable(.camera) {
                button("Take Photo", "camera", "capture-camera") { model.wantsCamera = true }
                // OWNER REVIEW: location at capture, off until turned on here.
                Toggle(isOn: Binding(get: { notesPlace }, set: { on in
                    notesPlace = on
                    guard on else { return }
                    if LocationService.shared.isDenied { model.locationRefused = true }
                    else { LocationService.shared.requestCapturePermission() }
                })) {
                    Label("Note Where Photos Are Taken", systemImage: "location")
                }
                .accessibilityIdentifier("capture-location")
            }
            #endif
            button("Choose Photos", "photo", "capture-library") { model.showPhotos = true }
            button("Choose Files", "folder", "capture-files") { model.showFiles = true }
            #if canImport(UIKit)
            if VNDocumentCameraViewController.isSupported {
                button("Scan Document", "doc.viewfinder", "capture-scan") { model.showScanner = true }
            }
            button("Paste", "doc.on.clipboard", "capture-paste") { model.paste() }
            #endif
        } label: {
            if titled {
                Label("Add from Photo or File", systemImage: "camera")
                    .appFont(size: 15, weight: .medium)
                    .foregroundStyle(theme.accent)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            } else {
                Image(systemName: "camera")
                    .appFont(size: 17, weight: .semibold)
                    .foregroundStyle(theme.accent)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
        }
        .disabled(model.isSaving)
        .accessibilityLabel("Add from Photo or File")
        .accessibilityIdentifier("capture-add")
    }

    private func button(_ title: String, _ icon: String, _ identifier: String, _ open: @escaping () -> Void) -> some View {
        Button {
            model.origin = origin
            guard InboxSmartFiling.isEnabled, !InboxOutbox.isGuest(SupabaseManager.shared.accountScope) else {
                model.refused = true
                return
            }
            open()
        } label: { Label(title, systemImage: icon) }
            .accessibilityIdentifier(identifier)
    }
}

#if canImport(UIKit)
extension InboxCaptureModel {
    /// What is on the clipboard, only when the person taps Paste (the system asks them first).
    func paste() {
        let board = UIPasteboard.general
        if board.hasImages, let image = board.image {
            savePhoto(image)
        } else if let text = board.url?.absoluteString ?? board.string, !text.isEmpty {
            savePasted(text)
        } else {
            report("There is nothing to paste.")
        }
    }

    /// One picture from the camera or the clipboard, written to a temporary file the save streams. Only the camera's
    /// has a place: the position is read once, now, and only if the person turned that on.
    func savePhoto(_ image: UIImage, fromCamera: Bool = false, defaults: UserDefaults = .standard) {
        guard beginLoading() else { return }
        let place: CapturedPlace? = fromCamera && defaults.bool(forKey: CaptureLocationStore.settingKey)
            && LocationService.shared.isAuthorized ? .init(takenAt: .now, fix: Task { await Self.oneFix() }) : nil
        Task {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-photo-\(UUID().uuidString).jpg")
            guard let data = await image.receiptUploadJPEG(maxDimension: 2600, maxBytes: Int(InboxOutbox.maxFileBytes)),
                  (try? data.write(to: url, options: [.atomic, .completeFileProtection])) != nil else {
                save([], failed: 1)
                return
            }
            save([.file(url, name: "Photo.jpg", type: .jpeg)], cleanup: [url], place: place)
        }
    }

    private static func oneFix() async -> PlaceMatch.Fix? {
        await withCheckedContinuation { continuation in
            LocationService.shared.requestCurrentLocation { location in
                continuation.resume(returning: location.map {
                    PlaceMatch.Fix(lat: $0.coordinate.latitude, lon: $0.coordinate.longitude, accuracy: $0.horizontalAccuracy,
                                   at: Int($0.timestamp.timeIntervalSince1970))
                })
            }
        }
    }
}
#endif

extension View {
    /// What `SmartCaptureButton` opens, and its one confirmation, for the screen it is on.
    func smartCapture(_ model: InboxCaptureModel) -> some View { modifier(SmartCaptureScreen(model: model)) }
}

private struct SmartCaptureScreen: ViewModifier {
    @Bindable var model: InboxCaptureModel
    @State private var showSettings = false
    @State private var showCamera = false
    @State private var cameraRefused = false
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.openURL) private var openURL

    func body(content: Content) -> some View {
        content
            // Behind the screen, so its own importers and pickers are left alone.
            .background { Color.clear.inboxCapturePresentations(model, launchScanner: .constant(false)) }
            #if canImport(UIKit)
            .fullScreenCover(isPresented: $showCamera) {
                ImagePickerView(sourceType: .camera) { image in
                    showCamera = false
                    if let image { model.savePhoto(image, fromCamera: true) }
                }
                .ignoresSafeArea()
            }
            .onChange(of: model.wantsCamera) {
                guard model.wantsCamera else { return }
                model.wantsCamera = false
                Task {
                    switch await CameraAccess.check() {
                    case .granted: showCamera = true
                    case .denied, .restricted: cameraRefused = true
                    case .unavailable: model.showPhotos = true
                    }
                }
            }
            #endif
            .alert("Camera access is off", isPresented: $cameraRefused) {
                Button("Choose a Photo") { model.showPhotos = true }
                Button("Open Settings") { if let url = URL(string: "app-settings:") { openURL(url) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("You can still choose a photo or a file.")
            }
            .alert("Location access is off", isPresented: $model.locationRefused) {
                Button("Open Settings") { if let url = URL(string: "app-settings:") { openURL(url) } }
                Button("Not Now", role: .cancel) {}
            } message: {
                Text("Photos are added without a place until you allow ClearList to use your location in Settings.")
            }
            .alert("Turn on Smart filing to add from a photo or file", isPresented: $model.refused) {
                Button("Open Settings") { showSettings = true }
                Button("Not Now", role: .cancel) {}
            } message: {
                Text(InboxOutbox.isGuest(SupabaseManager.shared.accountScope) ? InboxOutbox.signInMessage
                     : InboxIntentCapture.smartFilingOffMessage)
            }
            .sheet(isPresented: $showSettings) { SettingsView() }
            .overlay(alignment: .bottom) { status }
    }

    @ViewBuilder
    private var status: some View {
        if model.state != .idle {
            HStack(spacing: 10) {
                if case .done(let message) = model.state {
                    Text(message)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button { model.dismissStatus() } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close")
                    .accessibilityIdentifier("capture-status-close")
                } else {
                    ProgressView()
                    Text("Saving on device…")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
            }
            .appFont(size: 15, weight: .semibold)
            .foregroundStyle(Theme.current.text)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .styledCard()
            .shadow(color: .black.opacity(0.15), radius: 8, y: 3)
            .padding(.horizontal, 16)
            .padding(.bottom, 8)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("capture-status")
            .task(id: model.state) {
                guard case .done(let message) = model.state else { return }
                AccessibilityNotification.Announcement(message).post()
                try? await Task.sleep(for: .seconds(voiceOver ? 30 : 5))
                if !Task.isCancelled { model.dismissStatus() }
            }
        }
    }
}

// MARK: - By hand

/// What a waiting capture can become without being sent: a name, the list, its photo and the words read from it.
@MainActor
enum FileByHand {
    enum Outcome: Equatable {
        case saved
        /// Nothing was changed: no name, or a list that can't be added to.
        case refused
        /// It isn't waiting on this device any more (filed, dismissed, or ClearList has it now). Nothing was changed.
        case gone
        /// It is a picture that couldn't be read. Nothing was changed, so the picture is still there.
        case photoUnreadable

        /// What the sheet says. The same words as Android's.
        var message: String? {
            switch self {
            case .saved, .refused: nil
            case .gone: "This isn't waiting on this phone any more. Check your Inbox."   // OWNER REVIEW
            case .photoUnreadable: "That photo couldn't be read, so nothing was saved."   // OWNER REVIEW
            }
        }
    }

    static func isPicture(_ item: InboxOutboxItem) -> Bool { item.kind == .file && item.mimeType?.hasPrefix("image/") == true }

    /// What the sheet says about a file that isn't a picture: only its words can be kept.
    static func fileNote(_ item: InboxOutboxItem, words: String) -> String? {
        guard item.kind == .file, !isPicture(item) else { return nil }
        return words.isEmpty ? "Only the name is kept. The file itself is not."   // OWNER REVIEW
            : "The words read from the file are kept. The file itself is not."
    }

    /// The capture, while it is still only on this device.
    static func waiting(_ id: UUID, scope: String, in outbox: InboxOutbox) -> InboxOutboxItem? {
        guard let item = try? outbox.item(id: id, scope: scope), item.importID == nil else { return nil }
        return item
    }

    /// The person's Save. The capture is looked up again after `photo` has been made from its picture, and nothing waits
    /// between that and letting it go, so it is never made into two items; a picture that can't be read keeps the capture.
    static func file(_ id: UUID, scope: String, name: String, to list: ClearList, outbox: InboxOutbox, in context: ModelContext,
                     photo: (URL) async -> Data?) async -> Outcome {
        guard let found = waiting(id, scope: scope, in: outbox) else { return .gone }
        var picture: Data?
        if isPicture(found) {
            guard let url = outbox.payloadURL(for: found), let made = await photo(url) else {
                return waiting(id, scope: scope, in: outbox) == nil ? .gone : .photoUnreadable
            }
            picture = made
        }
        guard let item = waiting(id, scope: scope, in: outbox) else { return .gone }
        let saved = save(item, name: name, to: list, photo: picture, words: words(item, in: outbox), outbox: outbox, in: context)
        return saved == nil ? .refused : .saved
    }

    static func words(_ item: InboxOutboxItem, in outbox: InboxOutbox) -> String {
        if item.kind == .text {
            return outbox.payloadURL(for: item).flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
        }
        return outbox.sidecarText(for: item) ?? ""
    }

    /// The first line that says something, else the address's site.
    static func suggestedName(_ item: InboxOutboxItem, words: String) -> String {
        let line = words.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
            .first { $0.count > 2 && !$0.hasPrefix("Code:") }
        return String((line ?? item.url.flatMap { URL(string: $0)?.host() } ?? "").prefix(80))
    }

    /// Adds the item and lets the capture go. Nil, with nothing changed, without a name or a list that can be added to.
    @discardableResult
    static func save(_ item: InboxOutboxItem, name: String, to list: ClearList, photo: Data?, words: String,
                     outbox: InboxOutbox, in context: ModelContext) -> ListItem? {
        guard let added = ListDetailView.insertItem(named: name, into: list, smartSuggestions: false, learnsCustomItem: false,
                                                    in: context) else { return nil }
        if let link = ServerBounds.link(item.url) { added.link = link }
        if !words.isEmpty { added.notes = ServerBounds.text(words, limit: ServerBounds.notesLength) }
        added.photoData = photo
        if let record = CaptureLocationStore(scope: item.accountScope).record(capture: item.captureID) {
            added.setDetails(CapturePlace.adding(record.fix, to: added.details))
        }
        do { try context.save() } catch {
            context.delete(added)
            return nil
        }
        // The item is made: a capture that can't be removed now stays in the inbox rather than undoing it.
        _ = try? outbox.remove(id: item.id, scope: item.accountScope)
        return added
    }
}

struct FileByHandSheet: View {
    let itemID: UUID
    let onSaved: () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @State private var item: InboxOutboxItem?
    @State private var words = ""
    @State private var name = ""
    @State private var lists: [ClearList] = []
    @State private var listID: UUID?
    @State private var saving = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    TextField("Name", text: $name, axis: .vertical)
                        .accessibilityIdentifier("file-by-hand-name")
                    Picker("List", selection: $listID) {
                        ForEach(lists, id: \.id) { Text($0.name).tag(UUID?.some($0.id)) }
                    }
                    .accessibilityIdentifier("file-by-hand-list")
                    if let item, let note = FileByHand.fileNote(item, words: words) {
                        Text(note)
                            .appFont(size: 13)
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                    if let problem {
                        Text(problem)
                            .appFont(size: 13)
                            .foregroundStyle(Color.warningText)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("file-by-hand-note")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("File by Hand")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") {
                        // Set here, not in the task: a second tap finds it.
                        guard !saving else { return }
                        saving = true
                        Task { await save(); saving = false }
                    }
                        .disabled(saving || name.trimmingCharacters(in: .whitespaces).isEmpty || listID == nil || item == nil)
                        .accessibilityIdentifier("file-by-hand-save")
                }
            }
        }
        .presentationDetents([.medium, .large])
        .task(load)
    }

    private func load() {
        let scope = SupabaseManager.shared.accountScope
        guard let outbox = InboxOutbox.appGroup(), let found = FileByHand.waiting(itemID, scope: scope, in: outbox) else {
            problem = FileByHand.Outcome.gone.message
            return
        }
        item = found
        words = FileByHand.words(found, in: outbox)
        name = FileByHand.suggestedName(found, words: words)
        lists = CompanionInboxApplier.activeLists(in: modelContext, accountScope: scope).filter { CompanionInboxApplier.mayFile(into: $0) }
        let preferred = UserDefaults.standard.string(forKey: "clearlist.nativeGroceryListID") ?? ""
        listID = lists.first { list in
            list.id.uuidString.lowercased() == found.origin?.id
                || found.origin?.kind == "item" && list.items.contains { $0.id.uuidString.lowercased() == found.origin?.id }
        }?.id
            ?? CompanionInboxApplier.primaryWritableList(in: lists, preferredID: preferred)?.id
    }

    private func save() async {
        guard let item, let outbox = InboxOutbox.appGroup(), let list = lists.first(where: { $0.id == listID }) else { return }
        problem = nil
        let outcome = await FileByHand.file(item.id, scope: item.accountScope, name: name, to: list, outbox: outbox,
                                            in: modelContext) { url in
            #if canImport(UIKit)
            return await UIImage(contentsOfFile: url.path)?.receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)
            #else
            return nil
            #endif
        }
        guard outcome == .saved else {
            problem = outcome.message
            return
        }
        onSaved()
        dismiss()
    }
}

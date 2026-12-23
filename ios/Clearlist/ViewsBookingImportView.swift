//
//  ViewsBookingImportView.swift
//  Clearlist
//
//  Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11): the sheet's
//  phase 1 (choose a source: paste, scan, photo or PDF), phase 2 (reading) and the error alert; phase 3 is
//  `BookingReviewView`. Opened from a trip's More menu (`.trip`) or from the share extension's inbox (`.shared`).
//  Everything from the booking is shown with `Text(verbatim:)`. Android: `feature/trip` `BookingImportScreen.kt`.
//

#if canImport(UIKit)
import SwiftData
import SwiftUI
import UniformTypeIdentifiers

struct BookingImportView: View {
    let target: BookingImportTarget
    /// Called with "Added 3 plans to Spring tour" after Add; the presenting screen shows it as a toast.
    var onAdded: (String) -> Void = { _ in }
    /// "Keep for Later" in the discard dialog (the inbox entry stays queued).
    var onKeepForLater: () -> Void = {}

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Query private var allLists: [ClearList]
    @StateObject private var model: BookingImportModel
    @ObservedObject private var scanAllowance = ScanAllowance.shared
    @State private var picker: PickerKind?
    @State private var showFileImporter = false
    @FocusState private var textFocused: Bool

    enum PickerKind: Identifiable {
        case camera, library
        var id: Self { self }
    }

    init(target: BookingImportTarget, onAdded: @escaping (String) -> Void = { _ in }, onKeepForLater: @escaping () -> Void = {}) {
        self.target = target
        self.onAdded = onAdded
        self.onKeepForLater = onKeepForLater
        _model = StateObject(wrappedValue: BookingImportModel(target: target, backend: .current))
    }

    private var lists: [ClearList] { TripTree.uniqueLists(allLists.filter { !$0.isDeleted }) }
    private var isShared: Bool { if case .shared = target { true } else { false } }

    var body: some View {
        NavigationStack {
            Group {
                switch model.phase {
                case .source: sourceForm
                case .reading: progress
                case .review: BookingReviewView(model: model, lists: lists, onAdd: add)
                }
            }
            .styledCanvas()
            .navigationTitle(model.phase == .review ? "Review Booking" : "Import Booking")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark", action: cancel)
                        .accessibilityIdentifier("booking-cancel")
                }
            }
        }
        .accessibilityIdentifier("booking-import")
        .interactiveDismissDisabled(isShared)
        .task { await scanAllowance.refresh() }
        .onChange(of: model.phase) { _, phase in
            if phase == .reading { AccessibilityNotification.Announcement("Reading your booking").post() }
        }
        .onDisappear { model.abandon() }
        .sheet(item: $picker) { kind in
            ImagePickerView(sourceType: kind == .camera ? .camera : .photoLibrary) { image in
                picker = nil
                if let image { Task { await use(image) } }
            }
        }
        .fileImporter(isPresented: $showFileImporter, allowedContentTypes: [.pdf]) { result in
            if case .success(let url) = result { usePDF(at: url) }
        }
        .alert("Couldn't Read the Booking", isPresented: .init(
            get: { model.failure != nil }, set: { if !$0 { model.failure = nil } })) {
            Button("OK", role: .cancel) { model.failure = nil }
        } message: {
            Text(verbatim: errorMessage)
        }
        .confirmationDialog(AIScanNotice.title, isPresented: Binding(
            get: { model.noticePending },
            set: { if !$0 { model.cancelNotice() } }
        ), titleVisibility: .visible, presenting: model.pendingNoticeLists) { lists in
            Button(AIScanNotice.continueButton) { model.continueNotice(lists: lists) }
            Button(AIScanNotice.cancelButton, role: .cancel) { model.cancelNotice() }
        } message: { _ in
            Text(AIScanNotice.bookingMessage)
        }
        .confirmationDialog("Discard the Shared Booking?", isPresented: $model.showDiscardDialog, titleVisibility: .visible) {
            Button("Discard", role: .destructive) {
                model.discardShared()
                finish()
            }
            Button("Keep for Later") {
                onKeepForLater()
                finish()
            }
            Button("Keep Editing", role: .cancel) {}
        }
    }

    private var errorMessage: String {
        guard let failure = model.failure else { return "" }
        return failure.refunded ? failure.message + "\n\n" + "This didn't use one of your free AI scans." : failure.message
    }

    // MARK: Actions

    private func cancel() {
        if isShared {
            model.showDiscardDialog = true
        } else {
            finish()
        }
    }

    private func finish() {
        model.abandon()
        dismiss()
    }

    private func add() {
        guard let result = model.add(lists: lists, in: modelContext) else { return }
        onAdded(BookingText.addedMessage(count: result.added, trip: result.tripName))
        dismiss()
    }

    private func use(_ image: UIImage) async {
        guard let jpeg = await image.receiptUploadJPEG() else {
            model.failure = .init(message: "Couldn't read that photo.", refunded: false)
            return
        }
        let thumb = image.preparingThumbnail(of: CGSize(width: 96, height: 96))?.jpegData(compressionQuality: 0.7)
        model.setPhoto(jpeg, thumbnail: thumb)
        // A picked photo or scan is read at once, as Scan Receipt reads its photo (it does nothing signed out).
        model.startReading(lists: lists)
    }

    private func usePDF(at url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        guard size <= 100_000_000, let data = try? Data(contentsOf: url) else {
            model.failure = .init(message: "That PDF is too large to read.", refunded: false)
            return
        }
        model.setPDF(data, name: url.lastPathComponent)
        // Read at once too, unless the PDF is locked (or signed out): then Read Booking stays.
        model.startReading(lists: lists)
    }

    // MARK: Phase 1

    private var sourceForm: some View {
        Form {
            Group {
                Section {
                    Text("Paste a booking email, or scan a ticket or PDF. ClearList reads it with AI and shows you the plans before adding anything.")
                        .font(.app(.subheadline))
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("booking-intro")
                }
                Section {
                    if let file = model.file {
                        fileRow(file)
                    } else {
                        textArea
                        if model.textIsCut {
                            note("The text is long, so only the start will be read.", id: "booking-text-cut")
                        }
                    }
                    if let file = model.file {
                        if file.locked {
                            Text("This PDF is locked or damaged, so it can't be read.")
                                .font(.app(.footnote)).foregroundStyle(Color.warningText)
                                .accessibilityIdentifier("booking-pdf-locked")
                        } else if file.firstPageOnly {
                            note("This PDF is long, so only its first page will be read.", id: "booking-pdf-first-page")
                        }
                    }
                }
                Section { sourceButtons }
                Section {
                    if model.isSignedIn {
                        if let balance = scanAllowance.current {
                            Label(ScanBalanceText.scannerLine(balance), systemImage: "sparkles")
                                .font(.app(.footnote)).foregroundStyle(.secondary)
                                .accessibilityIdentifier("booking-allowance")
                        }
                    } else {
                        Text("Sign in to import bookings.")
                            .font(.app(.footnote)).foregroundStyle(.secondary)
                            .accessibilityIdentifier("booking-signed-out")
                    }
                    Text("Reading a booking uses one of your free AI scans. What you share is sent to Anthropic to read it. ClearList does not keep the booking text or photo.")
                        .font(.app(.footnote)).foregroundStyle(.secondary)
                        .accessibilityIdentifier("booking-footnote")
                }
                Section {
                    Button { model.startReading(lists: lists) } label: {
                        Text("Read Booking").frame(maxWidth: .infinity)
                    }
                    .prominentButton()
                    .disabled(!model.canRead)
                    .accessibilityHint(model.canRead ? "" : (model.isSignedIn ? "Paste the whole confirmation email." : "Sign in first."))
                    .accessibilityIdentifier("booking-read")
                }
            }
            .styledRow()
        }
        .styledList()
        .scrollDismissesKeyboard(.interactively)
    }

    private func note(_ text: LocalizedStringKey, id: String) -> some View {
        Text(text).font(.app(.footnote)).foregroundStyle(.secondary).accessibilityIdentifier(id)
    }

    private var textArea: some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack(alignment: .topLeading) {
                TextEditor(text: $model.text)
                    .frame(minHeight: 140)
                    .focused($textFocused)
                    .accessibilityIdentifier("booking-text")
                if model.text.isEmpty {
                    Text("Paste the booking here")
                        .foregroundStyle(.tertiary)
                        .padding(.top, 8).padding(.leading, 5)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            PasteButton(payloadType: String.self) { strings in
                if let pasted = strings.first { model.text = pasted }
            }
            .accessibilityIdentifier("booking-paste")
        }
    }

    private func fileRow(_ file: BookingImportModel.File) -> some View {
        HStack(spacing: 12) {
            if let data = file.thumbnail, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill().frame(width: 44, height: 44)
                    .clipShape(RoundedRectangle(cornerRadius: 6)).accessibilityHidden(true)
            } else {
                Image(systemName: "doc").font(.app(size: 24)).foregroundStyle(.secondary).frame(width: 44, height: 44)
                    .accessibilityHidden(true)
            }
            Text(verbatim: file.name).font(.app(.body)).lineLimit(2)
            Spacer()
            Button("Remove") { model.removeFile() }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("booking-file-remove")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("booking-file")
    }

    @ViewBuilder
    private var sourceButtons: some View {
        let scan = Button { picker = .camera } label: {
            Label("Scan Ticket", systemImage: "camera").frame(maxWidth: .infinity)
        }
        .accessibilityIdentifier("booking-scan")
        let photo = Button { picker = .library } label: {
            Label("Choose Photo", systemImage: "photo").frame(maxWidth: .infinity)
        }
        .accessibilityIdentifier("booking-photo")
        let pdf = Button { showFileImporter = true } label: {
            Label("Choose PDF", systemImage: "doc.richtext").frame(maxWidth: .infinity)
        }
        .accessibilityIdentifier("booking-pdf")
        AdaptiveButtons(spacing: 8) {
            if BookingBackend.cameraAvailable { scan }
            photo
            pdf
        }
        .buttonStyle(.bordered)
        .controlSize(.regular)
    }

    // MARK: Phase 2

    private var progress: some View {
        VStack(spacing: 14) {
            ProgressView()
            Text(model.findingPlaces ? "Finding places…" : "Reading your booking…")
                .font(.app(.headline))
            Text("Finding flights, trains, hotels and events")
                .font(.app(.subheadline)).foregroundStyle(.secondary)
        }
        .multilineTextAlignment(.center)
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("booking-progress")
    }
}

/// "Added 3 plans to Spring tour": the toast on the screen that presented the import. It goes by itself after a few
/// seconds, and has no Undo (deleting the plans is the undo).
struct BookingAddedToast: View {
    let message: String
    let onDone: () -> Void

    var body: some View {
        // The app's one toast (`ToastBar`, house style 12), read as one element: the message.
        ToastBar(message: message, systemImage: "checkmark.circle.fill")
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("booking-added")
            .onAppear { AccessibilityNotification.Announcement(message).post() }
            .task {
                try? await Task.sleep(for: .seconds(5))
                onDone()
            }
    }
}
#endif

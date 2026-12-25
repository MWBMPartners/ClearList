//
//  ViewsOCRScanSheet.swift
//  Clearlist
//
//  Camera / photo-library OCR sheet.
//  Flow: source picker → UIImagePickerController → Vision OCR → item preview → add to list.
//  Half-folded, the live camera stands on the top half and takes the photo
//  itself; the items it reads lie on the flat bottom half, ready to add, while
//  the top half shows the photo they came from.
//

#if canImport(UIKit)
import SwiftUI
import SwiftData

// MARK: - Scanned Item Model

struct OCRScannedItem: Identifiable {
    let id       = UUID()
    var name:      String
    let emoji:     String
    var isSelected: Bool = true
}

// MARK: - OCR Scan Sheet

struct OCRScanSheet: View {

    let accentColor: Color
    /// Called with the names of all selected items when the user taps "Add".
    let onAdd: ([String]) -> Void
    /// A photo to read at once.
    var initialImage: UIImage? = nil

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.self) private var environment

    @State private var phase: ScanPhase = .pickSource
    @State private var items: [OCRScannedItem] = []
    @State private var pickerSourceType: UIImagePickerController.SourceType = .photoLibrary
    @State private var showPicker = false
    /// Text recognition in flight; replaced by a newer scan, cancelled on close.
    @State private var ocrTask: Task<Void, Never>?
    /// The live camera on the top half while half-folded.
    @State private var camera = ScannerCameraModel(mode: .photos)
    @State private var isCapturing = false
    /// A small copy of the photo being read, for the top half while folded.
    @State private var photo: UIImage?

    enum ScanPhase { case pickSource, processing, preview, noText }

    // MARK: Body

    var body: some View {
        NavigationStack {
            FoldArrangement { posture in
                // The flat bottom half (or the whole sheet): what it read.
                switch phase {
                case .pickSource:
                    if posture.isFolded { foldedPickSource } else { pickSourceView }
                case .processing:   processingView
                case .preview:      previewView
                case .noText:       noTextView
                }
            } secondary: { _ in
                // The upright top half: the camera, then the photo it took.
                if phase == .pickSource {
                    ScannerCameraArea(model: camera, purpose: "photograph a list")
                } else {
                    ScannerPhotoArea(image: photo)
                }
            }
            .navigationTitle("Scan List")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
                if case .preview = phase {
                    ToolbarItem(placement: .topBarTrailing) {
                        BarButton("Rescan", systemImage: "arrow.counterclockwise") {
                            phase = .pickSource
                            items = []
                            photo = nil
                        }
                    }
                }
            }
        }
        .sheet(isPresented: $showPicker) {
            ImagePickerView(sourceType: pickerSourceType) { image in
                showPicker = false
                if let image {
                    read(image)
                } else {
                    phase = .pickSource
                }
            }
        }
        .task {
            if let initialImage, phase == .pickSource { read(initialImage) }
        }
        .onDisappear {
            ocrTask?.cancel()
            ocrTask = nil
        }
    }

    // MARK: - Pick Source (half-folded)

    /// The camera is already up on the top half: take the photo from here.
    private var foldedPickSource: some View {
        ScannerCaptureControls(
            title: "Point the camera at your list",
            message: "Hold it steady and take the photo. The items it reads appear here, ready to add.",
            accentColor: accentColor,
            camera: camera,
            isCapturing: isCapturing,
            captureTitle: "Take Photo",
            libraryTitle: "Choose from Library",
            onCapture: capture,
            onLibrary: {
                pickerSourceType = .photoLibrary
                showPicker = true
            }
        )
    }

    private func capture() {
        guard !isCapturing else { return }
        isCapturing = true
        Task {
            let image = await camera.capturePhoto()
            isCapturing = false
            if let image { read(image) }
        }
    }

    private func read(_ image: UIImage) {
        photo = image.scannerPreview()
        phase = .processing
        performOCR(on: image)
    }

    // MARK: - Pick Source

    private var pickSourceView: some View {
        ImageSourcePicker(
            title: "Scan a List",
            message: "Take a photo or choose a screenshot to import items automatically.",
            accentColor: accentColor,
            cameraTitle: "Take a Photo",
            libraryTitle: "Choose from Library"
        ) { source in
            pickerSourceType = source
            showPicker = true
        }
    }

    // MARK: - Processing

    private var processingView: some View {
        VStack(spacing: 16) {
            Spacer()
            ProgressView().scaleEffect(1.4)
            Text("Reading text…")
                .appFont(size: 17)
                .foregroundStyle(.secondary)
            Spacer()
        }
    }

    // MARK: - Preview

    private var previewView: some View {
        VStack(spacing: 0) {
            List {
                Group {
                    Section {
                        // Rows go by id, not index bindings: "Rescan" empties `items`
                        // while the list is still on screen.
                        ForEach(items) { item in
                            Button {
                                withAnimation(.spring(response: 0.25, dampingFraction: 0.6)) {
                                    if let index = items.firstIndex(where: { $0.id == item.id }) {
                                        items[index].isSelected.toggle()
                                    }
                                }
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: item.isSelected
                                          ? "checkmark.circle.fill" : "circle")
                                        .appFont(size: 22)
                                        .foregroundStyle(item.isSelected
                                                         ? accentColor : Color.systemGray3)
                                    NamedItemPicture(name: item.name, emoji: item.emoji, size: 26)
                                    Text(item.name).appFont(size: 16)
                                    Spacer()
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(item.name)
                            .accessibilityAddTraits(item.isSelected ? .isSelected : [])
                        }
                    } header: {
                        HStack {
                            Text("^[\(items.count) item](inflect: true) found")
                                .appFont(size: 13, weight: .semibold)
                                .textCase(nil)
                            Spacer()
                            let allSelected = items.allSatisfy(\.isSelected)
                            Button(allSelected ? "Deselect All" : "Select All") {
                                let next = !allSelected
                                withAnimation {
                                    for i in items.indices { items[i].isSelected = next }
                                }
                            }
                            .appFont(size: 13)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                            // The 44 pt target reaches into the header's padding, so it keeps its height.
                            .padding(.vertical, -13)
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .listStyle(.insetGrouped)

            // ── Add Selected button ───────────────────────────────────────
            VStack(spacing: 0) {
                Divider()
                let selectedCount = items.filter(\.isSelected).count
                Button {
                    let names = items.filter(\.isSelected).map(\.name)
                    guard !names.isEmpty else { return }
                    onAdd(names)
                    dismiss()
                } label: {
                    (selectedCount == 0
                         ? Text("Select Items to Add")
                         : Text("Add ^[\(selectedCount) Item](inflect: true)"))
                        .appFont(size: 17, weight: .semibold)
                        // Nothing ticked: the instruction in the secondary text on the field grey (white on grey was 1.7:1).
                        .foregroundStyle(selectedCount == 0 ? Theme.current.textSecondary : Theme.current.onAccentFill)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(
                            selectedCount == 0 ? Theme.current.field : Theme.current.accentFill,
                            in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                        )
                }
                .disabled(selectedCount == 0)
                .buttonStyle(.tactile)
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 28)
            }
            .background(Theme.current.surface)
        }
    }

    // MARK: - No Text

    private var noTextView: some View {
        ContentUnavailableView {
            Label("No Text Found", systemImage: "text.viewfinder")
        } description: {
            Text("Couldn't find any text in that photo. Try a clearer image with better lighting.")
        } actions: {
            // White or black on the list's colour, whichever reads, as Take a Photo's.
            Button("Try Again") {
                photo = nil
                phase = .pickSource
            }
            .buttonStyle(.borderedProminent)
            .tint(accentColor)
            .foregroundStyle(accentColor.textOnFill(in: environment))
        }
    }

    // MARK: - Vision OCR

    private func performOCR(on image: UIImage) {
        ocrTask?.cancel()
        ocrTask = Task {
            let lines = await ReceiptScannerService.recogniseText(in: image).map(\.text)
            // Closed, or a newer photo was picked, while the text was being read.
            guard !Task.isCancelled else { return }
            let parsed = OCRScanSheet.parseItems(from: lines, in: modelContext)
            if parsed.isEmpty {
                phase = .noText
            } else {
                items = parsed
                withAnimation { phase = .preview }
            }
        }
    }

    // MARK: - Text Parsing

    /// Emoji resolve as they will when added, so the user's saved choices show.
    static func parseItems(from lines: [String], in context: ModelContext) -> [OCRScannedItem] {
        var seen   = Set<String>()
        var result = [OCRScannedItem]()

        for raw in lines {
            let cleaned = cleanLine(raw)
            // Length gate: skip very short or very long strings
            guard cleaned.count >= 2, cleaned.count <= 80 else { continue }
            // Skip short all-caps lines (likely section headers: "PRODUCE", "DAIRY")
            let letters = cleaned.filter(\.isLetter)
            if letters.count > 1,
               cleaned == cleaned.uppercased(),
               cleaned.count <= 20 { continue }
            // Deduplicate
            let key = cleaned.lowercased()
            guard !seen.contains(key) else { continue }
            seen.insert(key)

            result.append(OCRScannedItem(
                name:  cleaned,
                emoji: CustomEmojiService.customEmoji(for: cleaned, in: context) ?? ""
            ))
        }
        return result
    }

    private static func cleanLine(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return s }

        // Strip leading bullet / dash characters
        let bullets: Set<Character> = ["-", "•", "–", "—", "*", "✓", "☑", "☐", "□", "✗", "·", "◦", "▪"]
        if let first = s.first, bullets.contains(first) {
            s = String(s.dropFirst()).trimmingCharacters(in: .whitespaces)
        } else if let first = s.first, first.isNumber {
            // Strip "1. ", "2) ", "3: " style numbering
            let afterDigits = s.drop(while: { $0.isNumber })
            if let next = afterDigits.first, ".):" .contains(next) {
                s = String(afterDigits.dropFirst()).trimmingCharacters(in: .whitespaces)
            }
        }

        guard !s.isEmpty else { return s }
        return s.prefix(1).uppercased() + s.dropFirst()
    }
}

#endif

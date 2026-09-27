//
//  ViewsOCRScanSheet.swift
//  Clearlist
//
//  Camera / photo-library OCR sheet.
//  Flow: source picker → UIImagePickerController → Vision OCR → item preview → add to list.
//

#if canImport(UIKit)
import SwiftUI
import Vision

// MARK: - Scanned Item Model

struct OCRScannedItem: Identifiable {
    let id       = UUID()
    var name:      String
    let emoji:     String
    let category:  AisleCategory
    var isSelected: Bool = true
}

// MARK: - OCR Scan Sheet

struct OCRScanSheet: View {

    let accentColor: Color
    /// Called with the names of all selected items when the user taps "Add".
    let onAdd: ([String]) -> Void

    @Environment(\.dismiss) private var dismiss

    @State private var phase: ScanPhase = .pickSource
    @State private var items: [OCRScannedItem] = []
    @State private var pickerSourceType: UIImagePickerController.SourceType = .photoLibrary
    @State private var showPicker = false

    enum ScanPhase { case pickSource, processing, preview, noText }

    // MARK: Body

    var body: some View {
        NavigationStack {
            Group {
                switch phase {
                case .pickSource:   pickSourceView
                case .processing:   processingView
                case .preview:      previewView
                case .noText:       noTextView
                }
            }
            .navigationTitle("Scan List")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                if case .preview = phase {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Rescan") {
                            items = []
                            phase = .pickSource
                        }
                    }
                }
            }
        }
        .sheet(isPresented: $showPicker) {
            ImagePickerView(sourceType: pickerSourceType) { image in
                showPicker = false
                if let image {
                    phase = .processing
                    performOCR(on: image)
                } else {
                    phase = .pickSource
                }
            }
        }
    }

    // MARK: - Pick Source

    private var pickSourceView: some View {
        VStack(spacing: 32) {
            Spacer()

            Image(systemName: "doc.text.viewfinder")
                .font(.system(size: 64))
                .foregroundStyle(accentColor)

            VStack(spacing: 8) {
                Text("Scan a List")
                    .font(.system(size: 24, weight: .bold))
                Text("Take a photo or choose a screenshot\nto import items automatically.")
                    .font(.system(size: 16))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }

            VStack(spacing: 12) {
                if UIImagePickerController.isSourceTypeAvailable(.camera) {
                    Button {
                        pickerSourceType = .camera
                        showPicker = true
                    } label: {
                        Label("Take a Photo", systemImage: "camera.fill")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 15)
                            .background(accentColor,
                                        in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }

                Button {
                    pickerSourceType = .photoLibrary
                    showPicker = true
                } label: {
                    Label("Choose from Library", systemImage: "photo.on.rectangle.angled")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(.primary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(Color.secondarySystemBackground,
                                    in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 32)

            Spacer()
        }
    }

    // MARK: - Processing

    private var processingView: some View {
        VStack(spacing: 16) {
            Spacer()
            ProgressView().scaleEffect(1.4)
            Text("Reading text…")
                .font(.system(size: 17))
                .foregroundStyle(.secondary)
            Spacer()
        }
    }

    // MARK: - Preview

    private var previewView: some View {
        VStack(spacing: 0) {
            List {
                Section {
                    ForEach($items) { $item in
                        HStack(spacing: 12) {
                            Image(systemName: item.isSelected
                                  ? "checkmark.circle.fill" : "circle")
                                .font(.system(size: 22))
                                .foregroundStyle(item.isSelected
                                                 ? accentColor : Color.systemGray3)
                            Text(item.emoji).font(.system(size: 20))
                            Text(item.name).font(.system(size: 16))
                            Spacer()
                        }
                        .contentShape(Rectangle())
                        .onTapGesture {
                            withAnimation(.spring(response: 0.25, dampingFraction: 0.6)) {
                                item.isSelected.toggle()
                            }
                        }
                    }
                } header: {
                    HStack {
                        Text("\(items.count) item\(items.count == 1 ? "" : "s") found")
                            .font(.system(size: 13, weight: .semibold))
                            .textCase(nil)
                        Spacer()
                        let allSelected = items.allSatisfy(\.isSelected)
                        Button(allSelected ? "Deselect All" : "Select All") {
                            let next = !allSelected
                            withAnimation {
                                for i in items.indices { items[i].isSelected = next }
                            }
                        }
                        .font(.system(size: 13))
                    }
                }
            }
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
                    Text(selectedCount == 0
                         ? "Select Items to Add"
                         : "Add \(selectedCount) Item\(selectedCount == 1 ? "" : "s")")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(
                            selectedCount == 0 ? Color.systemGray3 : accentColor,
                            in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                        )
                }
                .disabled(selectedCount == 0)
                .buttonStyle(.plain)
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 28)
            }
            .background(.regularMaterial)
        }
    }

    // MARK: - No Text

    private var noTextView: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "text.viewfinder")
                .font(.system(size: 56))
                .foregroundStyle(.secondary)
            VStack(spacing: 8) {
                Text("No Text Found")
                    .font(.system(size: 20, weight: .bold))
                Text("Couldn't find any text in that photo.\nTry a clearer image with better lighting.")
                    .font(.system(size: 15))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            Button("Try Again") { phase = .pickSource }
                .buttonStyle(.borderedProminent)
                .tint(accentColor)
            Spacer()
        }
        .padding(.horizontal, 32)
    }

    // MARK: - Vision OCR

    private func performOCR(on image: UIImage) {
        guard let cgImage = image.cgImage else {
            phase = .noText
            return
        }
        let orientation = CGImagePropertyOrientation(image.imageOrientation)
        Task {
            // Vision is CPU-intensive — run off the main thread
            let lines: [String] = await Task.detached(priority: .userInitiated) {
                let request = VNRecognizeTextRequest()
                request.recognitionLevel       = .accurate
                request.usesLanguageCorrection = true
                let handler = VNImageRequestHandler(cgImage: cgImage, orientation: orientation, options: [:])
                try? handler.perform([request])
                return (request.results ?? [])
                    .compactMap { $0.topCandidates(1).first?.string }
            }.value

            // EmojiMatchingService may be @MainActor-inferred; parse here on main
            let parsed = OCRScanSheet.parseItems(from: lines)
            if parsed.isEmpty {
                phase = .noText
            } else {
                items = parsed
                withAnimation { phase = .preview }
            }
        }
    }

    // MARK: - Text Parsing

    static func parseItems(from lines: [String]) -> [OCRScannedItem] {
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
                name:     cleaned,
                emoji:    EmojiMatchingService.bestEmoji(for: cleaned),
                category: EmojiMatchingService.bestCategory(for: cleaned)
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

// MARK: - UIImagePickerController Wrapper

private struct ImagePickerView: UIViewControllerRepresentable {
    let sourceType: UIImagePickerController.SourceType
    let onImage: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType    = sourceType
        picker.allowsEditing = false
        picker.delegate      = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onImage: onImage) }

    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let onImage: (UIImage?) -> Void
        init(onImage: @escaping (UIImage?) -> Void) { self.onImage = onImage }

        func imagePickerController(_ picker: UIImagePickerController,
                                   didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            onImage(info[.originalImage] as? UIImage)
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { onImage(nil) }
    }
}
#endif

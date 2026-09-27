//
//  ViewsReceiptScannerView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

#if canImport(UIKit)
import SwiftUI
import SwiftData

// MARK: - Receipt Scanner View

struct ReceiptScannerView: View {

    /// A photo to parse immediately (e.g. the receipt found in the user's Photos).
    var initialImage: UIImage? = nil
    /// The list the scan was started from; receipt check-off targets it when set.
    var targetList: ClearList? = nil

    @Environment(\.dismiss)      private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var phase: ScanPhase = .pickSource
    @State private var capturedImage: UIImage?
    @State private var parsedReceipt: ParsedReceipt?
    @State private var pickerSourceType: UIImagePickerController.SourceType = .photoLibrary
    @State private var showPicker = false
    @State private var showFilePicker = false
    @State private var usingClaudeVision = false
    @State private var claudeError: String? = nil

    private let accentColor = Color(hex: "#2DD4BF") // teal

    enum ScanPhase { case pickSource, processing, noItems, review }

    var body: some View {
        NavigationStack {
            Group {
                switch phase {
                case .pickSource:  pickSourceView
                case .processing:  processingView
                case .noItems:     noItemsView
                case .review:
                    if let receipt = parsedReceipt, let image = capturedImage {
                        ReceiptReviewView(
                            parsed: receipt,
                            image: image,
                            accentColor: accentColor,
                            targetList: targetList,
                            aiFallbackMessage: claudeError
                        )
                    }
                }
            }
            .navigationTitle(phase == .review ? "" : "Scan Receipt")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if phase != .review {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                }
            }
        }
        .task {
            if let initialImage, capturedImage == nil { process(initialImage) }
        }
        .sheet(isPresented: $showPicker) {
            ReceiptImagePickerView(sourceType: pickerSourceType) { image in
                showPicker = false
                if let image { process(image) } else { phase = .pickSource }
            }
        }
        .sheet(isPresented: $showFilePicker) {
            ReceiptDocumentPicker { image in
                showFilePicker = false
                if let image { process(image) } else { phase = .pickSource }
            }
        }
    }

    // MARK: Pick Source

    private var pickSourceView: some View {
        VStack(spacing: 32) {
            Spacer()

            Image(systemName: "doc.text.viewfinder")
                .font(.system(size: 64))
                .foregroundStyle(accentColor)

            VStack(spacing: 8) {
                Text("Add Receipt")
                    .font(.system(size: 24, weight: .bold))
                Text("Photograph a paper receipt, upload a\nscreenshot, or import a digital receipt.")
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
                        Label("Scan Paper Receipt", systemImage: "camera.fill")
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
                    Label("Upload Screenshot or Photo", systemImage: "photo.on.rectangle.angled")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(.primary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(Color.secondarySystemBackground,
                                    in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)

                Button {
                    showFilePicker = true
                } label: {
                    Label("Import from Files", systemImage: "folder.fill")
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

    // MARK: Processing

    private var processingView: some View {
        VStack(spacing: 20) {
            Spacer()

            if let img = capturedImage {
                Image(uiImage: img)
                    .resizable()
                    .scaledToFit()
                    .frame(maxHeight: 200)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .shadow(radius: 4)
            }

            if usingClaudeVision {
                // Animated Claude logo-like indicator
                ZStack {
                    Circle()
                        .fill(accentColor.opacity(0.12))
                        .frame(width: 56, height: 56)
                    Image(systemName: "sparkles")
                        .font(.system(size: 24, weight: .medium))
                        .foregroundStyle(accentColor)
                }
                Text("Analysing with AI…")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(.primary)
                Text("Claude Vision is reading your receipt")
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
            } else {
                ProgressView()
                    .scaleEffect(1.4)
                Text("Reading receipt…")
                    .font(.system(size: 17))
                    .foregroundStyle(.secondary)
                Text("Extracting items, prices, and totals")
                    .font(.system(size: 14))
                    .foregroundStyle(.tertiary)
            }

            // Non-blocking error banner while the on-device fallback runs
            if let claudeError {
                ReceiptAIFallbackBanner(message: claudeError)
                    .padding(.horizontal, 20)
            }

            Spacer()
        }
        .padding(.horizontal, 32)
    }

    // MARK: No Items

    private var noItemsView: some View {
        VStack(spacing: 20) {
            Spacer()

            Image(systemName: "doc.text.magnifyingglass")
                .font(.system(size: 56))
                .foregroundStyle(.secondary)

            VStack(spacing: 8) {
                Text("No Items Found")
                    .font(.system(size: 22, weight: .bold))
                Text("We couldn't read any items on this receipt. Try a sharper, well-lit photo of the whole receipt.")
                    .font(.system(size: 15))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }

            if let claudeError {
                ReceiptAIFallbackBanner(message: claudeError)
            }

            VStack(spacing: 12) {
                Button {
                    capturedImage = nil
                    parsedReceipt = nil
                    phase = .pickSource
                } label: {
                    Text("Try Another Photo")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(accentColor,
                                    in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)

                Button("Enter Items Manually") {
                    withAnimation { phase = .review }
                }
                .font(.system(size: 15, weight: .medium))
                .foregroundStyle(accentColor)
                .frame(minHeight: 44)
            }

            Spacer()
        }
        .padding(.horizontal, 32)
    }

    // MARK: Process

    private func process(_ image: UIImage) {
        capturedImage = image
        phase = .processing
        ShoppingActivityService.shared.startReceiptScan()
        usingClaudeVision = ClaudeReceiptService.isConfigured
        claudeError = nil

        Task {
            var parsed: ParsedReceipt

            if ClaudeReceiptService.isConfigured {
                do {
                    // Primary path: Claude Vision — far more accurate for complex receipts
                    parsed = try await ClaudeReceiptService.parse(image: image)
                } catch {
                    // Graceful fallback: log the error, use on-device OCR instead
                    let msg = (error as? ClaudeReceiptError)?.errorDescription
                        ?? error.localizedDescription
                    claudeError = msg
                    usingClaudeVision = false

                    let lines = await ReceiptScannerService.recogniseText(in: image)
                    parsed = ReceiptScannerService.parse(lines: lines)
                }
            } else {
                // No API key — use on-device Vision OCR
                let lines = await ReceiptScannerService.recogniseText(in: image)
                ShoppingActivityService.shared.updateReceiptScan(itemsFound: lines.count, storeName: nil)
                parsed = ReceiptScannerService.parse(lines: lines)
            }

            ShoppingActivityService.shared.updateReceiptScan(
                itemsFound: parsed.items.count,
                storeName: parsed.storeName
            )
            ShoppingActivityService.shared.endAll()
            self.parsedReceipt = parsed
            withAnimation { phase = parsed.items.isEmpty ? .noItems : .review }
        }
    }
}

// MARK: - AI Fallback Banner

/// Tells the user the AI parse failed and on-device OCR was used instead.
struct ReceiptAIFallbackBanner: View {
    let message: String

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle")
                .font(.system(size: 12))
                .foregroundStyle(.orange)
            Text("AI unavailable — used on-device OCR. \(message)")
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
        }
        .padding(10)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
    }
}

// MARK: - Image Picker (Receipt-specific wrapper)

private struct ReceiptImagePickerView: UIViewControllerRepresentable {
    let sourceType: UIImagePickerController.SourceType
    let onImage: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = sourceType
        picker.allowsEditing = false
        picker.delegate = context.coordinator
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

// MARK: - Document Picker (Files app — images & PDFs)

import UniformTypeIdentifiers

private struct ReceiptDocumentPicker: UIViewControllerRepresentable {
    let onImage: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let types: [UTType] = [.image, .png, .jpeg, .heic, .pdf]
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.delegate = context.coordinator
        picker.allowsMultipleSelection = false
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onImage: onImage) }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onImage: (UIImage?) -> Void
        init(onImage: @escaping (UIImage?) -> Void) { self.onImage = onImage }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            guard let url = urls.first else { onImage(nil); return }

            if url.pathExtension.lowercased() == "pdf" {
                onImage(renderPDFFirstPage(url: url))
            } else if let data = try? Data(contentsOf: url), let image = UIImage(data: data) {
                onImage(image)
            } else {
                onImage(nil)
            }
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            onImage(nil)
        }

        /// Renders the first page of a PDF as a UIImage for OCR processing.
        private func renderPDFFirstPage(url: URL) -> UIImage? {
            guard let doc = CGPDFDocument(url as CFURL),
                  let page = doc.page(at: 1) else { return nil }

            let rect = page.getBoxRect(.mediaBox)
            let scale: CGFloat = 2.0 // render at 2x for better OCR accuracy
            let size = CGSize(width: rect.width * scale, height: rect.height * scale)

            let renderer = UIGraphicsImageRenderer(size: size)
            return renderer.image { ctx in
                ctx.cgContext.setFillColor(UIColor.white.cgColor)
                ctx.cgContext.fill(CGRect(origin: .zero, size: size))

                ctx.cgContext.translateBy(x: 0, y: size.height)
                ctx.cgContext.scaleBy(x: scale, y: -scale)
                ctx.cgContext.drawPDFPage(page)
            }
        }
    }
}

// MARK: - Preview

#Preview("Receipt Scanner") {
    ReceiptScannerView()
        .modelContainer(.preview)
}
#endif

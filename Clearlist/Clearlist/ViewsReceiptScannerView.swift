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
    /// Shown while parsing, then released: a receipt keeps only what was read from it.
    @State private var capturedImage: UIImage?
    @State private var parsedReceipt: ParsedReceipt?
    @State private var pickerSourceType: UIImagePickerController.SourceType = .photoLibrary
    @State private var showPicker = false
    @State private var showFilePicker = false
    @State private var usingClaudeVision = false
    @State private var claudeError: String? = nil
    /// The running parse; cancelled when a new photo is picked or the scanner closes.
    @State private var processingTask: Task<Void, Never>?
    /// The receipt-scan Live Activity this scanner started and hasn't ended yet.
    @State private var scanID: String?
    @ObservedObject private var scanStore = ScanStore.shared
    @State private var showScanPacks = false
    /// The server refused the scan for want of AI scans; it resumes when the sheet closes.
    @State private var pausedForScanLimit = false
    /// What was chosen on the scan-packs sheet; nil when it was closed without a choice.
    @State private var scanPacksChoice: ScanPacksChoice?
    @State private var isClosed = false

    private let accentColor = Color(hex: "#2DD4BF") // teal

    enum ScanPhase { case pickSource, processing, noItems, review }
    enum ScanPacksChoice { case ai, onDevice }

    var body: some View {
        NavigationStack {
            Group {
                switch phase {
                case .pickSource:  pickSourceView
                case .processing:  processingView
                case .noItems:     noItemsView
                case .review:
                    if let receipt = parsedReceipt {
                        ReceiptReviewView(
                            parsed: receipt,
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
            if let initialImage, phase == .pickSource { process(initialImage) }
        }
        .task { await scanStore.refresh() }
        .onDisappear {
            // Cancel closes the sheet mid-parse: stop the parse and end only this scan's activity.
            isClosed = true
            processingTask?.cancel()
            processingTask = nil
            endScanActivity()
        }
        .sheet(isPresented: $showPicker) {
            ImagePickerView(sourceType: pickerSourceType) { image in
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
        .sheet(isPresented: $showScanPacks, onDismiss: resumeAfterScanPacks) {
            NavigationStack {
                ScanPacksView(
                    outOfScans: pausedForScanLimit,
                    onScanWithAI: pausedForScanLimit ? { closeScanPacks(choosing: .ai) } : nil,
                    onScanOnDevice: pausedForScanLimit ? { closeScanPacks(choosing: .onDevice) } : nil
                )
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { showScanPacks = false }
                    }
                }
            }
        }
    }

    // MARK: Pick Source

    private var pickSourceView: some View {
        ImageSourcePicker(
            title: "Add Receipt",
            message: "Photograph a paper receipt, upload a\nscreenshot, or import a digital receipt.",
            accentColor: accentColor,
            cameraTitle: "Scan Paper Receipt",
            libraryTitle: "Upload Screenshot or Photo",
            onFiles: { showFilePicker = true }
        ) { source in
            pickerSourceType = source
            showPicker = true
        }
        .safeAreaInset(edge: .bottom) { scanAllowance }
    }

    /// The signed-in account's AI scans; opens the scan packs.
    @ViewBuilder
    private var scanAllowance: some View {
        if let balance = scanStore.currentBalance {
            Button {
                pausedForScanLimit = false
                showScanPacks = true
            } label: {
                Label(ScanBalanceText.scannerLine(balance), systemImage: "sparkles")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows your AI scans and scan packs.")
            .accessibilityIdentifier("scan-allowance")
            .padding(.bottom, 8)
        }
    }

    private func closeScanPacks(choosing choice: ScanPacksChoice) {
        scanPacksChoice = choice
        showScanPacks = false
    }

    /// Continues the scan the server refused: with AI once scans were added and
    /// that was chosen, otherwise on this device.
    private func resumeAfterScanPacks() {
        let choice = scanPacksChoice
        scanPacksChoice = nil
        guard pausedForScanLimit else { return }
        pausedForScanLimit = false
        guard !isClosed, phase == .processing, let image = capturedImage else { return }
        switch choice {
        case .ai:       process(image)
        case .onDevice: process(image, useAI: false)
        case nil:       process(image, useAI: false, notice: "You're out of AI scans this month.")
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

    /// Reads `image`, with AI when available (`useAI`), else on this device;
    /// `notice` explains why AI wasn't used.
    private func process(_ image: UIImage, useAI: Bool = true, notice: String? = nil) {
        processingTask?.cancel()
        endScanActivity()
        capturedImage = image
        phase = .processing
        let scanID = ShoppingActivityService.shared.startReceiptScan()
        self.scanID = scanID
        let tryAI = useAI && ClaudeReceiptService.isConfigured
        usingClaudeVision = tryAI
        claudeError = notice

        processingTask = Task {
            var aiParsed: ParsedReceipt?
            if tryAI {
                do {
                    // Primary path: Claude Vision — far more accurate for complex receipts
                    aiParsed = try await ClaudeReceiptService.parse(image: image)
                } catch is ScanLimitError {
                    // Out of AI scans: offer packs before falling back; the sheet resumes the scan.
                    guard !Task.isCancelled else { return }
                    endScanActivity()
                    usingClaudeVision = false
                    processingTask = nil
                    pausedForScanLimit = true
                    showScanPacks = true
                    return
                } catch {
                    guard !Task.isCancelled else { return }
                    // Graceful fallback: surface the error, use on-device OCR instead
                    claudeError = (error as? ClaudeReceiptError)?.errorDescription ?? error.localizedDescription
                    usingClaudeVision = false
                }
            }
            guard !Task.isCancelled else { return }
            let parsed: ParsedReceipt
            if let aiParsed {
                parsed = aiParsed
            } else {
                parsed = ReceiptScannerService.parse(lines: await ReceiptScannerService.recogniseText(in: image))
            }
            // Dismissed (or replaced by another photo) while parsing: touch nothing.
            guard !Task.isCancelled else { return }

            ShoppingActivityService.shared.updateReceiptScan(
                itemsFound: parsed.items.count,
                storeName: parsed.storeName,
                scanID: scanID
            )
            endScanActivity()
            self.parsedReceipt = parsed
            capturedImage = nil
            processingTask = nil
            withAnimation { phase = parsed.items.isEmpty ? .noItems : .review }
        }
    }

    /// Ends this scanner's receipt-scan activity, never a shopping trip's.
    private func endScanActivity() {
        guard let scanID else { return }
        self.scanID = nil
        ShoppingActivityService.shared.endReceiptScan(scanID: scanID)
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
            guard let scale = ReceiptPDF.renderScale(for: rect.size) else { return nil }
            let size = CGSize(width: (rect.width * scale).rounded(), height: (rect.height * scale).rounded())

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

/// Sizing for rendering a PDF receipt page to an image.
enum ReceiptPDF {
    /// Longest rendered side; a poster-sized page at 2x would need gigabytes of bitmap.
    static let maxPixelDimension: CGFloat = 4096

    /// 2x for OCR accuracy, reduced so the longest side fits `maxPixelDimension`; nil for
    /// an empty or malformed page box.
    static func renderScale(for size: CGSize) -> CGFloat? {
        guard size.width.isFinite, size.height.isFinite, size.width >= 1, size.height >= 1 else { return nil }
        return min(2, maxPixelDimension / max(size.width, size.height))
    }
}

// MARK: - Preview

#Preview("Receipt Scanner") {
    ReceiptScannerView()
        .modelContainer(.preview)
}
#endif

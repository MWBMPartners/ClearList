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

/// What the camera is for: a grocery receipt (the default), or a restaurant bill to split (holiday plan M7).
enum ScanPurpose { case groceries, bill }

struct ReceiptScannerView: View {

    /// A photo to parse immediately (e.g. the receipt found in the user's Photos).
    var initialImage: UIImage? = nil
    /// The list the scan was started from; receipt check-off targets it when set.
    var targetList: ClearList? = nil
    var purpose: ScanPurpose = .groceries
    /// A bill saved from the editor (`.bill` only); the scanner then closes.
    var onBillSaved: ((BillRef) -> Void)? = nil

    @Environment(\.dismiss)      private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var phase: ScanPhase = .pickSource
    /// Shown while parsing, then released: a receipt keeps only what was read from it.
    @State private var capturedImage: UIImage?
    @State private var parsedReceipt: ParsedReceipt?
    @State private var billDraft: BillDraft?
    @State private var pickerSourceType: UIImagePickerController.SourceType = .photoLibrary
    @State private var showPicker = false
    @State private var showFilePicker = false
    @State private var usingClaudeVision = false
    @State private var claudeError: String? = nil
    /// The scan was read with the person's own Anthropic key (DEV-04).
    @State private var usedPersonalKey = false
    /// A photo held until the person has seen the one-time AI notice (DEV-01).
    @State private var noticeImage: UIImage?
    /// The running parse; cancelled when a new photo is picked or the scanner closes.
    @State private var processingTask: Task<Void, Never>?
    /// The receipt-scan Live Activity this scanner started and hasn't ended yet.
    @State private var scanID: String?
    @ObservedObject private var scanAllowance = ScanAllowance.shared
    /// The live camera on the top half while half-folded.
    @State private var camera = ScannerCameraModel(mode: .photos)
    @State private var isCapturing = false
    /// A small copy of the receipt photo, for the top half while folded (the
    /// receipt saved keeps only what was read from it).
    @State private var photo: UIImage?

    /// The scanner's teal for text and buttons: deep in light mode (5.5:1 on white, and white on it), bright in dark
    /// (9.1:1 on the sheet). The bright teal alone was 1.9:1 on white.
    private let accentColor = Color(light: "#0F766E", dark: "#2DD4BF")
    /// The bright teal, only for the AI sparkles' circle (decoration, not text).
    private let sparkleColor = Color(hex: "#2DD4BF")

    @Environment(\.self) private var environment

    enum ScanPhase { case pickSource, processing, noItems, review }

    var body: some View {
        NavigationStack {
            // Half-folded, the camera (then the photo) stands on the top half
            // and what it read lies on the flat bottom half; otherwise the
            // sheet is as it always was.
            FoldArrangement { posture in
                switch phase {
                case .pickSource:
                    if posture.isFolded { foldedPickSource } else { pickSourceView }
                case .processing:  processingView(showsPhoto: !posture.isFolded)
                case .noItems:     noItemsView
                case .review:
                    if purpose == .bill, let draft = billDraft {
                        BillEditorView(mode: .new(draft, list: targetList), aiFallbackMessage: claudeError) { ref in
                            onBillSaved?(ref)
                            dismiss()
                        }
                    } else if let receipt = parsedReceipt {
                        ReceiptReviewView(
                            parsed: receipt,
                            accentColor: accentColor,
                            targetList: targetList,
                            aiFallbackMessage: claudeError,
                            usedPersonalKey: usedPersonalKey
                        )
                    }
                }
            } secondary: { _ in
                if phase == .pickSource {
                    ScannerCameraArea(model: camera, purpose: "photograph receipts")
                } else {
                    ScannerPhotoArea(image: photo)
                }
            }
            .navigationTitle(phase == .review ? (purpose == .bill ? "New Bill" : "") : purpose == .bill ? "Scan Bill" : "Scan Receipt")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if phase != .review {
                    ToolbarItem(placement: .cancellationAction) {
                        BarButton("Cancel", systemImage: "xmark") { dismiss() }
                    }
                }
            }
        }
        .task {
            if let initialImage, phase == .pickSource { process(initialImage) }
        }
        .task { await scanAllowance.refresh() }
        .onDisappear {
            // Cancel closes the sheet mid-parse: stop the parse and end only this scan's activity.
            processingTask?.cancel()
            processingTask = nil
            endScanActivity()
        }
        .confirmationDialog(AIScanNotice.title, isPresented: Binding(get: { noticeImage != nil }, set: { if !$0 { noticeImage = nil } }),
                            titleVisibility: .visible) {
            Button(AIScanNotice.continueButton) {
                guard let image = noticeImage else { return }
                noticeImage = nil
                if let id = SupabaseManager.shared.currentUserId { AIScanNotice.accept(accountID: id, now: Date()) }
                process(image)
            }
            Button(AIScanNotice.onDeviceButton) {
                guard let image = noticeImage else { return }
                noticeImage = nil
                process(image, onDeviceOnly: true)
            }
        } message: {
            Text(AIScanNotice.message)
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
    }

    // MARK: Pick Source

    private var pickTitle: String { purpose == .bill ? "Add Bill" : "Add Receipt" }

    private var pickMessage: String {
        purpose == .bill ? "Photograph the bill, or upload a photo or screenshot of it."
            : "Photograph a paper receipt, upload a screenshot, or import a digital receipt."
    }

    private var cameraTitle: String { purpose == .bill ? "Scan Paper Bill" : "Scan Paper Receipt" }

    private var billManualTitle: String? { purpose == .bill ? "Enter Bill Manually" : nil }

    private var billManualAction: (() -> Void)? {
        guard purpose == .bill else { return nil }
        return { enterBillManually() }
    }

    private var pickSourceView: some View {
        ImageSourcePicker(
            title: pickTitle,
            message: pickMessage,
            accentColor: accentColor,
            cameraTitle: cameraTitle,
            libraryTitle: "Upload Screenshot or Photo",
            onFiles: { showFilePicker = true },
            manualTitle: billManualTitle,
            manualIdentifier: "scanner-bill-manual",
            onManual: billManualAction
        ) { source in
            pickerSourceType = source
            showPicker = true
        }
        .safeAreaInset(edge: .bottom) {
            if let balance = scanAllowance.current {
                Label(ScanBalanceText.scannerLine(balance), systemImage: "sparkles")
                    .font(.app(.footnote))
                    .foregroundStyle(Theme.current.textSecondary)
                    .padding(.bottom, 8)
                    .accessibilityIdentifier("scan-allowance")
            }
        }
    }

    // MARK: Pick Source (half-folded)

    /// The camera is already up on the top half: take the photo from here.
    private var foldedPickSource: some View {
        ScannerCaptureControls(
            title: purpose == .bill ? "Point the camera at the bill" : "Point the camera at the receipt",
            message: "Lay it flat with all of it in view and take the photo. What it reads appears here to check and save.",
            accentColor: accentColor,
            camera: camera,
            isCapturing: isCapturing,
            captureTitle: cameraTitle,
            libraryTitle: "Upload Screenshot or Photo",
            note: scanAllowance.current.map { ScanBalanceText.scannerLine($0) },
            onCapture: capture,
            onLibrary: {
                pickerSourceType = .photoLibrary
                showPicker = true
            },
            onFiles: { showFilePicker = true },
            manualTitle: billManualTitle,
            manualIdentifier: "scanner-bill-manual",
            onManual: billManualAction
        )
    }

    /// An empty bill to fill in by hand.
    private func enterBillManually() {
        billDraft = BillDraft(currency: CurrencyFormat.currencyCode)
        claudeError = nil
        withAnimation { phase = .review }
    }

    private func capture() {
        guard !isCapturing else { return }
        isCapturing = true
        Task {
            let image = await camera.capturePhoto()
            isCapturing = false
            if let image { process(image) }
        }
    }

    // MARK: Processing

    /// Half-folded, the photo is on the top half instead.
    private func processingView(showsPhoto: Bool) -> some View {
        VStack(spacing: 20) {
            Spacer()

            if showsPhoto, let img = capturedImage {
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
                        .fill(sparkleColor.opacity(0.12))
                        .frame(width: 56, height: 56)
                    Image(systemName: "sparkles")
                        .font(.app(size: 24, weight: .medium))
                        .foregroundStyle(sparkleColor)
                }
                Text(purpose == .bill ? "Reading your bill…" : "Analysing with AI…")
                    .appFont(size: 17, weight: .medium)
                    .foregroundStyle(.primary)
                Text(purpose == .bill ? "Finding lines, service and tip" : "Reading your receipt…")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
            } else {
                ProgressView()
                    .scaleEffect(1.4)
                Text(purpose == .bill ? "Reading bill…" : "Reading receipt…")
                    .appFont(size: 17)
                    .foregroundStyle(Theme.current.textSecondary)
                Text(purpose == .bill ? "Extracting lines and prices" : "Extracting items, prices, and totals")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
            }

            // Non-blocking error banner while the on-device fallback runs
            if let claudeError {
                ReceiptAIFallbackBanner(message: claudeError, isBill: purpose == .bill)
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
                .appFont(size: 56)
                .foregroundStyle(.secondary)

            VStack(spacing: 8) {
                Text(purpose == .bill ? "No Lines Found" : "No Items Found")
                    .appFont(size: 22, weight: .bold)
                Text(purpose == .bill ? "We couldn't read any lines on this bill. Try a sharper photo, or enter it by hand."
                     : "We couldn't read any items on this receipt. Try a sharper, well-lit photo of the whole receipt.")
                    .appFont(size: 15)
                    .foregroundStyle(Theme.current.textSecondary)
                    .multilineTextAlignment(.center)
            }

            if let claudeError {
                ReceiptAIFallbackBanner(message: claudeError, isBill: purpose == .bill)
            }

            VStack(spacing: 12) {
                Button {
                    capturedImage = nil
                    parsedReceipt = nil
                    billDraft = nil
                    photo = nil
                    phase = .pickSource
                } label: {
                    Text("Try Another Photo")
                        .appFont(size: 16, weight: .semibold)
                        .foregroundStyle(accentColor.textOnFill(in: environment))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 15)
                        .background(accentColor,
                                    in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)

                Button(purpose == .bill ? "Enter Bill Manually" : "Enter Items Manually") {
                    if purpose == .bill { enterBillManually() } else { withAnimation { phase = .review } }
                }
                .accessibilityIdentifier(purpose == .bill ? "scanner-bill-manual" : "scanner-items-manual")
                .appFont(size: 15, weight: .medium)
                .foregroundStyle(accentColor)
                .frame(minHeight: 44)
            }

            Spacer()
        }
        .padding(.horizontal, 32)
    }

    // MARK: Process

    private func process(_ image: UIImage, onDeviceOnly: Bool = false) {
        // First AI scan on this account: the notice comes first, and the photo waits for the answer.
        if !onDeviceOnly, AIScanNotice.needed(accountID: SupabaseManager.shared.currentUserId) {
            processingTask?.cancel()
            noticeImage = image
            phase = .pickSource
            return
        }
        processingTask?.cancel()
        endScanActivity()
        capturedImage = image
        photo = image.scannerPreview()
        phase = .processing
        let scanID = ShoppingActivityService.shared.startReceiptScan()
        self.scanID = scanID
        usingClaudeVision = !onDeviceOnly && (purpose == .bill ? SupabaseManager.shared.isAuthenticated : ClaudeReceiptService.isConfigured)
        claudeError = nil
        usedPersonalKey = false

        if purpose == .bill {
            processingTask = Task {
                let outcome = await BillScanService.scan(image: image, onDeviceOnly: onDeviceOnly)
                // Dismissed (or replaced by another photo) while reading: touch nothing.
                guard !Task.isCancelled else { return }
                ShoppingActivityService.shared.updateReceiptScan(
                    itemsFound: outcome.draft.lines.count,
                    storeName: outcome.draft.merchant ?? "Bill",
                    scanID: scanID
                )
                endScanActivity()
                claudeError = outcome.aiFallbackMessage
                billDraft = outcome.draft
                capturedImage = nil
                processingTask = nil
                withAnimation { phase = outcome.draft.lines.isEmpty ? .noItems : .review }
            }
            return
        }

        processingTask = Task {
            var aiParsed: ParsedReceipt?
            if !onDeviceOnly, ClaudeReceiptService.isConfigured {
                do {
                    // Primary path: Claude Vision — far more accurate for complex receipts
                    let read = try await ClaudeReceiptService.parseReporting(image: image)
                    aiParsed = read.receipt
                    usedPersonalKey = read.usedPersonalKey
                } catch {
                    guard !Task.isCancelled else { return }
                    // Graceful fallback: surface the error, use on-device OCR instead
                    claudeError = ErrorText.message(for: error)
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

/// Tells the user the AI didn't read the receipt or bill and the phone did instead; `message` says
/// why (a dropped connection, or the AI's own refusal), so the lead doesn't guess (audit M11).
struct ReceiptAIFallbackBanner: View {
    let message: String
    var isBill = false

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle")
                .appFont(size: 12)
                .foregroundStyle(.orange)
            Text(isBill ? "The AI didn't read this bill, so your phone did. Check the lines. \(message)"
                        : "The AI didn't read this receipt, so your phone did. Check the items. \(message)")
                .appFont(size: 12)
                .foregroundStyle(Theme.current.textSecondary)
        }
        .padding(10)
        .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 10))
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
                onImage(ReceiptPDF.firstPage(url: url))
            } else if let data = try? Data(contentsOf: url), let image = UIImage(data: data) {
                onImage(image)
            } else {
                onImage(nil)
            }
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            onImage(nil)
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

    /// Renders the first page of a PDF as a UIImage (for OCR, and for a booking PDF too long to send whole).
    static func firstPage(url: URL) -> UIImage? {
        CGPDFDocument(url as CFURL).flatMap { firstPage(document: $0) }
    }

    static func firstPage(data: Data) -> UIImage? {
        CGDataProvider(data: data as CFData).flatMap { CGPDFDocument($0) }.flatMap { firstPage(document: $0) }
    }

    private static func firstPage(document doc: CGPDFDocument) -> UIImage? {
        guard let page = doc.page(at: 1) else { return nil }

        let rect = page.getBoxRect(.mediaBox)
        guard let scale = renderScale(for: rect.size) else { return nil }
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

// MARK: - Preview

#Preview("Receipt Scanner") {
    ReceiptScannerView()
        .modelContainer(.preview)
}
#endif

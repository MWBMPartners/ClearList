//
//  ViewsBarcodeScannerSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Full-screen barcode scanner: the shared scanner camera reads EAN-13 (which
//  includes UPC-A), EAN-8, UPC-E and Code 128 barcodes, then BarcodeScannerService
//  fetches product info from Open Food Facts.
//
//  Closed or open, a product is added the moment it's found and the scanner
//  closes, as it always did. Half-folded (standing on the counter), the camera
//  takes the upright top half and the products it reads wait on the flat bottom
//  half, so you can scan several and add them together.
//
//  iOS only — AVCaptureSession requires UIKit.

#if canImport(UIKit)
import SwiftUI
import AVFoundation

// MARK: - Flow (pure, unit-tested)

nonisolated enum BarcodeScanFlow {
    enum Next: Equatable {
        /// Add it and close, as the scanner always did.
        case addAndClose
        /// Keep it with the others found, ready to add together.
        case keepForAdding
    }

    /// What happens to a product once it's looked up: half-folded, or with
    /// others already waiting (found before the phone was opened), it waits.
    static func afterLookup(isFolded: Bool, waiting: Int) -> Next {
        isFolded || waiting > 0 ? .keepForAdding : .addAndClose
    }
}

/// A product read while half-folded, waiting to be added.
struct ScannedProduct: Identifiable {
    let id = UUID()
    let barcode: String
    let product: BarcodeProductResult
}

// MARK: - Barcode Scanner Sheet

struct BarcodeScannerSheet: View {

    @Environment(\.dismiss) private var dismiss

    /// Called on the main actor with each resolved product to add.
    let onScanned: (BarcodeProductResult) -> Void

    @State private var camera = ScannerCameraModel(mode: .barcodes)
    @State private var isLookingUp   = false
    @State private var errorMessage: String?
    @State private var lastScanned:  String?   // prevents re-triggering on same barcode
    /// The product lookup in flight; cancelled when the scanner closes, so a
    /// Cancel during "Looking up product…" never adds the item afterwards.
    @State private var lookupTask: Task<Void, Never>?
    /// Products found while half-folded, waiting to be added.
    @State private var found: [ScannedProduct]
    @State private var isFolded = false

    init(found: [ScannedProduct] = [], onScanned: @escaping (BarcodeProductResult) -> Void) {
        _found = State(initialValue: found)
        self.onScanned = onScanned
    }

    var body: some View {
        // The controls lie over the camera, as always; half-folded the camera
        // stands on the top half and the controls and products lie flat below.
        FoldArrangement(showsSecondaryWhenFlat: true, onPostureChange: { isFolded = $0.isFolded }) { posture in
            if posture.isFolded { foldedControls } else { overlayControls }
        } secondary: { _ in
            ZStack {
                ScannerCameraArea(model: camera, purpose: "scan product barcodes")
                if camera.access == .granted && camera.hasCameraFacingAway {
                    ScannerOverlay()
                }
            }
            .ignoresSafeArea()
        }
        .preferredColorScheme(.dark)
        .onAppear {
            camera.onCode = { code in
                guard code != lastScanned, !isLookingUp else { return }
                lastScanned = code
                lookupTask?.cancel()
                lookupTask = Task { await lookup(code) }
            }
        }
        .onDisappear {
            lookupTask?.cancel()
            lookupTask = nil
        }
    }

    // MARK: Controls over the camera (closed or open)

    private var overlayControls: some View {
        VStack {
            HStack {
                Spacer()
                cancelButton
                    .padding()
            }

            Spacer()

            if !found.isEmpty {
                addFoundButton
                    .padding(.horizontal, 20)
                    .padding(.bottom, 12)
                    .readableWidth(420)
            }

            // Status pill at the bottom
            if camera.access == .granted {
                statusPill
                    .padding(.bottom, 50)
            }
        }
        .keepingClearOfOcclusions()
    }

    // MARK: Controls on the flat half (half-folded)

    private var foldedControls: some View {
        let theme = Theme.current
        return VStack(spacing: 0) {
            HStack(alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Scanned")
                        .font(.app(.title3, weight: .bold))
                        .foregroundStyle(theme.text)
                    (found.isEmpty ? Text("Products appear here, ready to add.")
                                   : Text("^[\(found.count) product](inflect: true) ready to add"))
                        .font(.app(.subheadline))
                        .foregroundStyle(theme.textSecondary)
                }
                Spacer()
                cancelButton
            }
            .padding(.horizontal, 20)
            .padding(.top, 16)

            if camera.access == .granted {
                statusPill
                    .padding(.top, 12)
            }

            List {
                ForEach(found) { scanned in
                    HStack(spacing: 12) {
                        Text(scanned.product.category.emoji)
                            .appFont(size: 24)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(scanned.product.name)
                                .font(.app(.body, weight: .semibold))
                                .lineLimit(2)
                            Text(scanned.product.category.displayName)
                                .font(.app(.footnote))
                                .foregroundStyle(theme.textSecondary)
                        }
                    }
                    .accessibilityElement(children: .combine)
                    .swipeActions {
                        Button("Remove", systemImage: "trash", role: .destructive) {
                            withAnimation { found.removeAll { $0.id == scanned.id } }
                        }
                    }
                }
                .styledRow()
            }
            .styledList()

            addFoundButton
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 20)
        }
        .readableWidth()
        .background(theme.canvas.ignoresSafeArea())
    }

    private var cancelButton: some View {
        Button("Cancel") {
            lookupTask?.cancel()
            dismiss()
        }
        .appFont(size: 17, weight: .medium)
        .foregroundStyle(.white)
        .padding(.horizontal, 20)
        .padding(.vertical, 14)
        .background(.ultraThinMaterial.opacity(0.6), in: Capsule())
    }

    private var addFoundButton: some View {
        Button {
            addFound()
        } label: {
            Label {
                found.isEmpty ? Text("Add Products") : Text("Add ^[\(found.count) Product](inflect: true)")
            } icon: {
                Image(systemName: "plus.circle.fill")
            }
            .accentButton(color: Theme.current.cta)
        }
        .buttonStyle(.tactile)
        .disabled(found.isEmpty)
        .accessibilityIdentifier("barcode-add-found")
    }

    private var statusPill: some View {
        Group {
            if isLookingUp {
                HStack(spacing: 10) {
                    ProgressView().tint(.white)
                    Text("Looking up product…")
                        .foregroundStyle(.white)
                }
            } else if let error = errorMessage {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.circle.fill")
                        .foregroundStyle(.orange)
                    Text(error)
                        .foregroundStyle(.white)
                }
            } else {
                HStack(spacing: 8) {
                    Image(systemName: "barcode.viewfinder")
                        .foregroundStyle(.white)
                    Text("Point at a product barcode")
                        .foregroundStyle(.white)
                }
            }
        }
        .appFont(size: 15, weight: .medium)
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(.black.opacity(0.55), in: Capsule())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.updatesFrequently)
    }

    // MARK: - Lookup

    private func lookup(_ barcode: String) async {
        isLookingUp = true
        errorMessage = nil
        // A screen reader can't see the pill: say a code was read, then what came of it.
        AccessibilityNotification.Announcement("Looking up product").post()
        do {
            let result = try await BarcodeScannerService.lookup(barcode: barcode)
            // Closed (Cancel, swipe, or a newer scan) while the lookup ran: add nothing.
            guard !Task.isCancelled else { return }
            isLookingUp = false
            switch BarcodeScanFlow.afterLookup(isFolded: isFolded, waiting: found.count) {
            case .addAndClose:
                AccessibilityNotification.Announcement("Added \(result.name)").post()
                dismiss()
                onScanned(result)
            case .keepForAdding:
                // The list isn't added to yet, so nothing else says a code was read.
                #if canImport(UIKit)
                HapticFeedback.notification(.success)
                #endif
                AccessibilityNotification.Announcement("Found \(result.name), ready to add").post()
                // The same product scanned again is already waiting.
                guard !found.contains(where: { $0.barcode == barcode }) else { return }
                withAnimation { found.append(ScannedProduct(barcode: barcode, product: result)) }
            }
        } catch {
            guard !Task.isCancelled else { return }
            isLookingUp = false
            errorMessage = ErrorText.message(for: error)
            if let errorMessage { AccessibilityNotification.Announcement(errorMessage).post() }
            // Auto-clear error and allow retry after 2.5 s
            try? await Task.sleep(for: .milliseconds(2500))
            guard !Task.isCancelled else { return }
            errorMessage = nil
            lastScanned  = nil
        }
    }

    private func addFound() {
        guard !found.isEmpty else { return }
        lookupTask?.cancel()
        let products = found.map(\.product)
        dismiss()
        products.forEach(onScanned)
    }

    /// The barcode kinds the scanner looks for.
    static let wantedCodeTypes: [AVMetadataObject.ObjectType] = [.ean13, .ean8, .upce, .code128]

    /// The wanted kinds this capture output supports. Assigning an unsupported
    /// kind to `metadataObjectTypes` raises an Objective-C exception (a crash).
    static func scanTypes(available: [AVMetadataObject.ObjectType]) -> [AVMetadataObject.ObjectType] {
        wantedCodeTypes.filter(available.contains)
    }
}

// MARK: - Scanner Overlay (viewfinder rectangle + corner marks)

private struct ScannerOverlay: View {

    var body: some View {
        GeometryReader { geo in
            let boxSize: CGFloat = min(geo.size.width * 0.65, 260)
            let cx = geo.size.width  / 2
            let cy = geo.size.height / 2 - 20   // slightly above center

            ZStack {
                // Dim everything outside the box
                Color.black.opacity(0.5)
                    .mask(
                        Rectangle()
                            .overlay(
                                RoundedRectangle(cornerRadius: 14)
                                    .frame(width: boxSize, height: boxSize)
                                    .position(x: cx, y: cy)
                                    .blendMode(.destinationOut)
                            )
                            .compositingGroup()
                    )

                // Corner brackets
                ForEach(corners(cx: cx, cy: cy, size: boxSize), id: \.self) { corner in
                    CornerBracket()
                        .stroke(.white, lineWidth: 3)
                        .frame(width: 28, height: 28)
                        .rotationEffect(corner.rotation)
                        .position(corner.position)
                }
            }
        }
    }

    private struct CornerConfig: Hashable {
        let position: CGPoint
        let rotation: Angle
    }

    private func corners(cx: CGFloat, cy: CGFloat, size: CGFloat) -> [CornerConfig] {
        let h = size / 2
        return [
            CornerConfig(position: CGPoint(x: cx - h, y: cy - h), rotation: .degrees(0)),
            CornerConfig(position: CGPoint(x: cx + h, y: cy - h), rotation: .degrees(90)),
            CornerConfig(position: CGPoint(x: cx + h, y: cy + h), rotation: .degrees(180)),
            CornerConfig(position: CGPoint(x: cx - h, y: cy + h), rotation: .degrees(270)),
        ]
    }
}

private struct CornerBracket: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path()
        let len: CGFloat = rect.width
        p.move(to:   CGPoint(x: rect.minX, y: rect.minY + len * 0.4))
        p.addLine(to: CGPoint(x: rect.minX, y: rect.minY))
        p.addLine(to: CGPoint(x: rect.minX + len * 0.4, y: rect.minY))
        return p
    }
}

#endif

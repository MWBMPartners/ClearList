//
//  ViewsBarcodeScannerSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Full-screen barcode scanner using AVCaptureSession + AVCaptureMetadataOutput.
//  Detects EAN-13 (which includes UPC-A), EAN-8, UPC-E and Code 128 barcodes,
//  then calls BarcodeScannerService to fetch product info from Open Food Facts.
//
//  iOS only — AVCaptureSession requires UIKit.

#if canImport(UIKit)
import SwiftUI
import AVFoundation

// MARK: - Barcode Scanner Sheet

struct BarcodeScannerSheet: View {

    @Environment(\.dismiss) private var dismiss

    /// Called on the main actor with the resolved product when scan succeeds.
    let onScanned: (BarcodeProductResult) -> Void

    @State private var camera: CameraAccess?   // nil until checked (and asked, the first time)
    @State private var isLookingUp   = false
    @State private var errorMessage: String?
    @State private var lastScanned:  String?   // prevents re-triggering on same barcode
    /// The product lookup in flight; cancelled when the scanner closes, so a
    /// Cancel during "Looking up product…" never adds the item afterwards.
    @State private var lookupTask: Task<Void, Never>?

    var body: some View {
        ZStack {
            if camera == .granted {
                // Camera feed
                BarcodeCameraView { code in
                    guard code != lastScanned, !isLookingUp else { return }
                    lastScanned = code
                    lookupTask?.cancel()
                    lookupTask = Task { await lookup(code) }
                }
                .ignoresSafeArea()

                // Viewfinder overlay
                ScannerOverlay()
                    .ignoresSafeArea()
            } else {
                Color.black.ignoresSafeArea()
                if let camera { cameraUnavailableView(camera) }
            }

            // Controls & status
            VStack {
                HStack {
                    Spacer()
                    Button("Cancel") {
                        lookupTask?.cancel()
                        dismiss()
                    }
                        .font(.system(size: 17, weight: .medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                        .background(.ultraThinMaterial.opacity(0.6), in: Capsule())
                        .padding()
                }

                Spacer()

                // Status pill at the bottom
                if camera == .granted {
                    statusPill
                }
            }
        }
        .preferredColorScheme(.dark)
        .task { camera = await CameraAccess.check() }
        .onDisappear {
            lookupTask?.cancel()
            lookupTask = nil
        }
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
        .font(.system(size: 15, weight: .medium))
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(.black.opacity(0.55), in: Capsule())
        .padding(.bottom, 50)
    }

    @ViewBuilder
    private func cameraUnavailableView(_ access: CameraAccess) -> some View {
        if let explanation = access.explanation {
            ContentUnavailableView {
                Label(explanation.title, systemImage: "barcode.viewfinder")
            } description: {
                Text(explanation.message)
            } actions: {
                if access == .denied {
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
        }
    }

    // MARK: - Lookup

    private func lookup(_ barcode: String) async {
        isLookingUp = true
        errorMessage = nil
        do {
            let result = try await BarcodeScannerService.lookup(barcode: barcode)
            // Closed (Cancel, swipe, or a newer scan) while the lookup ran: add nothing.
            guard !Task.isCancelled else { return }
            dismiss()
            onScanned(result)
        } catch {
            guard !Task.isCancelled else { return }
            isLookingUp = false
            errorMessage = error.localizedDescription
            // Auto-clear error and allow retry after 2.5 s
            try? await Task.sleep(for: .milliseconds(2500))
            guard !Task.isCancelled else { return }
            errorMessage = nil
            lastScanned  = nil
        }
    }

    /// The barcode kinds the scanner looks for.
    static let wantedCodeTypes: [AVMetadataObject.ObjectType] = [.ean13, .ean8, .upce, .code128]

    /// The wanted kinds this capture output supports. Assigning an unsupported
    /// kind to `metadataObjectTypes` raises an Objective-C exception (a crash).
    static func scanTypes(available: [AVMetadataObject.ObjectType]) -> [AVMetadataObject.ObjectType] {
        wantedCodeTypes.filter(available.contains)
    }
}

// MARK: - Camera Access

private enum CameraAccess {
    case granted, denied, restricted, unavailable

    /// Asks for access the first time; a device without a camera is `unavailable`.
    static func check() async -> CameraAccess {
        guard AVCaptureDevice.default(for: .video) != nil else { return .unavailable }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:    return .granted
        case .notDetermined: return await AVCaptureDevice.requestAccess(for: .video) ? .granted : .denied
        case .denied:        return .denied
        default:             return .restricted
        }
    }

    /// What to show in place of the camera feed; nil when access is granted.
    var explanation: (title: String, message: String)? {
        switch self {
        case .granted:     nil
        case .denied:      ("Camera Access Needed", "Allow camera access in Settings to scan product barcodes.")
        case .restricted:  ("Camera Restricted", "Camera access is restricted on this device, so barcodes can’t be scanned.")
        case .unavailable: ("No Camera Available", "This device has no camera for scanning barcodes.")
        }
    }
}

// MARK: - Camera View (UIViewRepresentable)

/// Backed by the preview layer itself, so the camera feed always fills the view.
private final class CameraPreviewView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
}

private struct BarcodeCameraView: UIViewRepresentable {

    let onCode: (String) -> Void

    /// Serial, so a stop queued as the sheet closes always runs after the start.
    private static let sessionQueue = DispatchQueue(label: "com.mwbm.Clearlist.barcode-session")

    func makeUIView(context: Context) -> UIView {
        let view = CameraPreviewView()
        view.backgroundColor = .black

        guard let device = AVCaptureDevice.default(for: .video),
              let input  = try? AVCaptureDeviceInput(device: device) else { return view }

        let session = AVCaptureSession()
        guard session.canAddInput(input) else { return view }
        session.addInput(input)

        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { return view }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(context.coordinator, queue: .main)
        output.metadataObjectTypes = BarcodeScannerSheet.scanTypes(available: output.availableMetadataObjectTypes)

        let preview = view.previewLayer
        preview.session      = session
        preview.videoGravity = .resizeAspectFill

        context.coordinator.session = session

        Self.sessionQueue.async { session.startRunning() }
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {}

    static func dismantleUIView(_ uiView: UIView, coordinator: Coordinator) {
        // Detections already queued on main (the session stops asynchronously)
        // must not start a lookup for a scanner that has closed.
        coordinator.isActive = false
        guard let session = coordinator.session else { return }
        sessionQueue.async { session.stopRunning() }
    }

    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        let onCode: (String) -> Void
        var session: AVCaptureSession?
        var isActive = true

        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }

        func metadataOutput(
            _ output: AVCaptureMetadataOutput,
            didOutput objects: [AVMetadataObject],
            from connection: AVCaptureConnection
        ) {
            guard isActive,
                  let obj   = objects.first as? AVMetadataMachineReadableCodeObject,
                  let value = obj.stringValue else { return }
            onCode(value)
        }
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

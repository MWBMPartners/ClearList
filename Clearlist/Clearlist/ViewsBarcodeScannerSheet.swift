//
//  ViewsBarcodeScannerSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Full-screen barcode scanner using AVCaptureSession + AVCaptureMetadataOutput.
//  Detects EAN-13, EAN-8, UPC-A/E, and QR codes, then calls BarcodeScannerService
//  to fetch product info from Open Food Facts.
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

    @State private var isLookingUp   = false
    @State private var errorMessage: String?
    @State private var lastScanned:  String?   // prevents re-triggering on same barcode

    var body: some View {
        ZStack {
            // Camera feed
            BarcodeCameraView { code in
                guard code != lastScanned, !isLookingUp else { return }
                lastScanned = code
                Task { await lookup(code) }
            }
            .ignoresSafeArea()

            // Viewfinder overlay
            ScannerOverlay()
                .ignoresSafeArea()

            // Controls & status
            VStack {
                HStack {
                    Spacer()
                    Button("Cancel") { dismiss() }
                        .font(.system(size: 17, weight: .medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                        .background(.ultraThinMaterial.opacity(0.6), in: Capsule())
                        .padding()
                }

                Spacer()

                // Status pill at the bottom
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
        }
        .preferredColorScheme(.dark)
    }

    // MARK: - Lookup

    private func lookup(_ barcode: String) async {
        isLookingUp = true
        errorMessage = nil
        do {
            let result = try await BarcodeScannerService.lookup(barcode: barcode)
            dismiss()
            onScanned(result)
        } catch {
            isLookingUp = false
            errorMessage = error.localizedDescription
            // Auto-clear error and allow retry after 2.5 s
            try? await Task.sleep(for: .milliseconds(2500))
            errorMessage = nil
            lastScanned  = nil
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
        output.metadataObjectTypes = [.ean13, .ean8, .upce, .code128]

        let preview = view.previewLayer
        preview.session      = session
        preview.videoGravity = .resizeAspectFill

        context.coordinator.session = session
        context.coordinator.preview = preview

        DispatchQueue.global(qos: .userInitiated).async { session.startRunning() }
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        let onCode: (String) -> Void
        var session: AVCaptureSession?
        var preview: AVCaptureVideoPreviewLayer?

        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }

        func metadataOutput(
            _ output: AVCaptureMetadataOutput,
            didOutput objects: [AVMetadataObject],
            from connection: AVCaptureConnection
        ) {
            guard let obj   = objects.first as? AVMetadataMachineReadableCodeObject,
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

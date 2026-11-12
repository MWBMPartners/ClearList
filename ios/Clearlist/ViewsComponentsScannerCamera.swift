//
//  ViewsComponentsScannerCamera.swift
//  Clearlist
//
//  The live camera the scanners share: barcodes (always) and, while the phone
//  is half-folded, photos of receipts and handwritten lists on the upright top
//  half. It keeps to a camera facing away from the person as the phone opens,
//  closes or rotates (see CameraDirection), and keeps the picture level.
//
//  Without a camera (Simulator, no access) the same area shows a placeholder
//  that says why, so the layout is the same either way.
//

#if canImport(UIKit)
import SwiftUI
import AVFoundation
import AVKit

// MARK: - Access

/// Whether the scanners may use a camera.
enum CameraAccess {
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
    func explanation(for purpose: String) -> (title: String, message: String)? {
        switch self {
        case .granted:     nil
        case .denied:      ("Camera Access Needed", "Allow camera access in Settings to \(purpose).")
        case .restricted:  ("Camera Restricted", "Camera access is restricted on this device, so you can’t \(purpose) here.")
        case .unavailable: ("No Camera Available", "This device has no camera to \(purpose).")
        }
    }
}

// MARK: - Model

/// What a scanner wants from its camera.
enum ScannerCameraMode {
    /// Product barcodes, reported as they're read.
    case barcodes
    /// Still photos, taken with `ScannerCameraModel.capturePhoto()`.
    case photos
}

/// A scanner's camera: access, whether one faces away from the person, and
/// photo capture. The preview creates the session; the model outlives layout
/// changes (opening or folding the phone moves the preview, not the model).
@Observable
final class ScannerCameraModel {
    let mode: ScannerCameraMode
    /// Nil until checked (and asked, the first time).
    private(set) var access: CameraAccess?
    /// False while every camera faces the person (a Duo turned so none faces away).
    fileprivate(set) var hasCameraFacingAway = true
    /// Called on the main actor for each barcode read (`.barcodes`).
    @ObservationIgnored var onCode: ((String) -> Void)?
    @ObservationIgnored fileprivate weak var controller: ScannerCameraController?

    init(mode: ScannerCameraMode) {
        self.mode = mode
    }

    func checkAccess() async {
        if access == nil { access = await CameraAccess.check() }
    }

    /// A photo from the camera facing away, upright; nil without a running camera.
    func capturePhoto() async -> UIImage? {
        await controller?.capturePhoto()
    }

    var canCapture: Bool { access == .granted && hasCameraFacingAway }
}

// MARK: - Session

/// Owns the capture session for one preview. Session changes run on a serial
/// queue; everything else on the main actor.
final class ScannerCameraController: NSObject, AVCaptureMetadataOutputObjectsDelegate {
    private let session = AVCaptureSession()
    private let mode: ScannerCameraMode
    private weak var model: ScannerCameraModel?
    private weak var previewLayer: AVCaptureVideoPreviewLayer?
    private var input: AVCaptureDeviceInput?
    private let metadataOutput = AVCaptureMetadataOutput()
    private let photoOutput = AVCapturePhotoOutput()
    /// Level preview and photos as the device turns (iOS 27.1 and later).
    private var rotation: AVCaptureDevice.RotationCoordinator?
    private var rotationObservation: NSKeyValueObservation?
    /// AVCaptureDeviceDirectionCoordinator (iOS 27.1 and later).
    private var directions: AnyObject?
    private var photoCaptures: [PhotoCapture] = []
    /// False once the preview is gone: late detections and callbacks do nothing.
    private var isActive = true

    /// Serial, so a stop queued as the scanner closes always runs after the start.
    private static let sessionQueue = DispatchQueue(label: "com.mwbm.Clearlist.scanner-camera")

    init(mode: ScannerCameraMode, model: ScannerCameraModel) {
        self.mode = mode
        self.model = model
        super.init()
    }

    /// Starts the default camera, then follows the direction coordinator.
    func start(in view: ScannerPreviewUIView) {
        previewLayer = view.previewLayer
        view.previewLayer.videoGravity = .resizeAspectFill
        view.previewLayer.session = session

        let first: AVCaptureDevice?
        switch CameraDirection.choice(facingAway: nil, current: nil) {
        case .systemDefault: first = AVCaptureDevice.default(for: .video)
        default: first = nil
        }
        guard let device = first, let input = try? AVCaptureDeviceInput(device: device) else { return }

        session.beginConfiguration()
        guard session.canAddInput(input) else { session.commitConfiguration(); return }
        session.addInput(input)
        self.input = input
        switch mode {
        case .barcodes:
            if session.canAddOutput(metadataOutput) {
                session.addOutput(metadataOutput)
                metadataOutput.setMetadataObjectsDelegate(self, queue: .main)
                metadataOutput.metadataObjectTypes = BarcodeScannerSheet.scanTypes(
                    available: metadataOutput.availableMetadataObjectTypes)
            }
        case .photos:
            if session.canAddOutput(photoOutput) { session.addOutput(photoOutput) }
        }
        session.commitConfiguration()

        if #available(iOS 27.1, *) {
            followRotation(of: device)
            followDirections(from: view)
        }
        let session = session
        Self.sessionQueue.async { session.startRunning() }
    }

    func stop() {
        isActive = false
        rotationObservation = nil
        rotation = nil
        directions = nil
        let session = session
        Self.sessionQueue.async { session.stopRunning() }
        for capture in photoCaptures { capture.finish(nil) }
        photoCaptures = []
    }

    // MARK: Direction (iOS 27.1)

    /// Every camera kind a scanner could use, including iPhone Duo's display cameras.
    @available(iOS 27.1, *)
    private static var directionDeviceTypes: [AVCaptureDevice.DeviceType] {
        CameraDirection.scanningPreference + [.builtInOuterUltraWideCamera, .builtInInnerUltraWideCamera]
    }

    @available(iOS 27.1, *)
    private func followDirections(from view: UIView) {
        let coordinator = AVCaptureDeviceDirectionCoordinator(
            view: view, deviceTypes: Self.directionDeviceTypes
        ) { [weak self] map in
            // Called on the main queue.
            MainActor.assumeIsolated { self?.directionsChanged(map) }
        }
        directions = coordinator
    }

    @available(iOS 27.1, *)
    private func directionsChanged(_ map: AVCaptureDeviceDirectionMap) {
        guard isActive else { return }
        let facingAway = map.backwardFacingDeviceDescriptors.map {
            CameraCandidate(uniqueID: $0.uniqueID, deviceType: $0.deviceType)
        }
        switch CameraDirection.choice(facingAway: facingAway, current: input?.device.uniqueID) {
        case .keepCurrent, .systemDefault:
            resumeIfPaused()
        case .switchTo(let uniqueID):
            if let device = AVCaptureDevice(uniqueID: uniqueID) { switchCamera(to: device) }
        case .noneFacingAway:
            model?.hasCameraFacingAway = false
            let session = session
            Self.sessionQueue.async { session.stopRunning() }
        }
    }

    private func resumeIfPaused() {
        guard model?.hasCameraFacingAway == false else { return }
        model?.hasCameraFacingAway = true
        let session = session
        Self.sessionQueue.async { if !session.isRunning { session.startRunning() } }
    }

    @available(iOS 27.1, *)
    private func switchCamera(to device: AVCaptureDevice) {
        guard let newInput = try? AVCaptureDeviceInput(device: device) else { return }
        let session = session, oldInput = input, readsBarcodes = mode == .barcodes, metadataOutput = metadataOutput
        input = newInput
        model?.hasCameraFacingAway = true
        Self.sessionQueue.async {
            session.beginConfiguration()
            if let oldInput { session.removeInput(oldInput) }
            if session.canAddInput(newInput) {
                session.addInput(newInput)
            } else if let oldInput, session.canAddInput(oldInput) {
                session.addInput(oldInput)
            }
            if readsBarcodes {
                // A different camera can read different codes; never ask for one it can't.
                metadataOutput.metadataObjectTypes = BarcodeScannerSheet.scanTypes(
                    available: metadataOutput.availableMetadataObjectTypes)
            }
            session.commitConfiguration()
            if !session.isRunning { session.startRunning() }
        }
        followRotation(of: device)
    }

    // MARK: Rotation (iOS 27.1)

    @available(iOS 27.1, *)
    private func followRotation(of device: AVCaptureDevice) {
        let coordinator = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: previewLayer)
        rotation = coordinator
        applyPreviewRotation(coordinator.videoRotationAngleForHorizonLevelPreview)
        // Delivered on the main queue.
        rotationObservation = coordinator.observe(\.videoRotationAngleForHorizonLevelPreview, options: [.new]) { [weak self] coordinator, _ in
            let angle = coordinator.videoRotationAngleForHorizonLevelPreview
            MainActor.assumeIsolated { self?.applyPreviewRotation(angle) }
        }
    }

    private func applyPreviewRotation(_ angle: CGFloat) {
        guard let connection = previewLayer?.connection, connection.isVideoRotationAngleSupported(angle) else { return }
        connection.videoRotationAngle = angle
    }

    // MARK: Photos

    func capturePhoto() async -> UIImage? {
        // Asking an output without a live video connection for a photo raises an exception.
        guard isActive, mode == .photos, session.outputs.contains(photoOutput),
              let connection = photoOutput.connection(with: .video),
              connection.isActive, connection.isEnabled else { return nil }
        if let rotation {
            let angle = rotation.videoRotationAngleForHorizonLevelCapture
            if connection.isVideoRotationAngleSupported(angle) { connection.videoRotationAngle = angle }
        }
        return await withCheckedContinuation { continuation in
            let capture = PhotoCapture { [weak self] image in
                continuation.resume(returning: image)
                self?.photoCaptures.removeAll { $0.isFinished }
            }
            photoCaptures.append(capture)
            photoOutput.capturePhoto(with: AVCapturePhotoSettings(), delegate: capture)
        }
    }

    // MARK: Barcodes

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject],
                        from connection: AVCaptureConnection) {
        // Detections already queued on main (the session stops asynchronously)
        // must not start a lookup for a scanner that has closed.
        guard isActive,
              let code = objects.first as? AVMetadataMachineReadableCodeObject,
              let value = code.stringValue else { return }
        model?.onCode?(value)
    }
}

/// One photo request; resumes its caller exactly once.
private final class PhotoCapture: NSObject, AVCapturePhotoCaptureDelegate {
    private var completion: ((UIImage?) -> Void)?
    var isFinished: Bool { completion == nil }

    init(completion: @escaping (UIImage?) -> Void) {
        self.completion = completion
    }

    func finish(_ image: UIImage?) {
        let completion = completion
        self.completion = nil
        completion?(image)
    }

    nonisolated func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto,
                                 error: Error?) {
        let data = error == nil ? photo.fileDataRepresentation() : nil
        // Main queue, in order: the photo arrives before the "capture finished" below.
        DispatchQueue.main.async {
            MainActor.assumeIsolated { self.finish(data.flatMap(UIImage.init(data:))) }
        }
    }

    /// Always the last callback: a capture that failed before a photo still answers.
    nonisolated func photoOutput(_ output: AVCapturePhotoOutput,
                                 didFinishCaptureFor resolvedSettings: AVCaptureResolvedPhotoSettings, error: Error?) {
        DispatchQueue.main.async {
            MainActor.assumeIsolated { self.finish(nil) }
        }
    }
}

// MARK: - Preview

/// Backed by the preview layer itself, so the camera feed always fills the view.
final class ScannerPreviewUIView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
}

private struct ScannerCameraPreview: UIViewRepresentable {
    let model: ScannerCameraModel

    func makeUIView(context: Context) -> ScannerPreviewUIView {
        let view = ScannerPreviewUIView()
        view.backgroundColor = .black
        view.clipsToBounds = true   // an aspect-filled feed never spills across the fold
        let controller = ScannerCameraController(mode: model.mode, model: model)
        context.coordinator.controller = controller
        model.controller = controller
        controller.start(in: view)
        return view
    }

    func updateUIView(_ uiView: ScannerPreviewUIView, context: Context) {}

    static func dismantleUIView(_ uiView: ScannerPreviewUIView, coordinator: Coordinator) {
        coordinator.controller?.stop()
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator {
        var controller: ScannerCameraController?
    }
}

// MARK: - Camera area

/// The camera feed, or, without one, a placeholder of the same size saying
/// why. `purpose` finishes "Allow camera access in Settings to …".
struct ScannerCameraArea: View {
    let model: ScannerCameraModel
    let purpose: String

    var body: some View {
        ZStack {
            Color.black
            if model.access == .granted {
                ScannerCameraPreview(model: model)
            }
            // The feed may run under the camera hardware; what's written here doesn't.
            notice
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .keepingClearOfOcclusions()
        }
        .clipped()
        .environment(\.colorScheme, .dark)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("scanner-camera")
        .task { await model.checkAccess() }
    }

    @ViewBuilder private var notice: some View {
        if model.access == .granted {
            if !model.hasCameraFacingAway {
                message(title: "Turn the Camera Around",
                        text: "No camera faces away from you like this. Turn or open the phone to scan.",
                        systemImage: "arrow.triangle.2.circlepath.camera")
            }
        } else if let access = model.access, let explanation = access.explanation(for: purpose) {
            VStack(spacing: 14) {
                message(title: explanation.title, text: explanation.message, systemImage: "camera.viewfinder")
                if access == .denied {
                    Button("Open Settings", systemImage: "gear") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
        }
    }

    private func message(title: String, text: String, systemImage: String) -> some View {
        VStack(spacing: 8) {
            Image(systemName: systemImage)
                .font(.app(size: 34))
                .foregroundStyle(.white.opacity(0.8))
                .accessibilityHidden(true)
            Text(title)
                .font(.app(.headline))
                .foregroundStyle(.white)
            Text(text)
                .font(.app(.subheadline))
                .foregroundStyle(.white.opacity(0.7))
                .multilineTextAlignment(.center)
        }
        .padding(24)
        .accessibilityElement(children: .combine)
    }
}
// MARK: - Photo area

/// The top half once a photo is taken: the photo being read, so the items
/// below can be checked against it.
struct ScannerPhotoArea: View {
    let image: UIImage?

    var body: some View {
        ZStack {
            Color.black
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .padding(16)
                    .accessibilityLabel("The photo being read")
            } else {
                Image(systemName: "photo")
                    .font(.app(size: 34))
                    .foregroundStyle(.white.opacity(0.5))
                    .accessibilityHidden(true)
            }
        }
        .environment(\.colorScheme, .dark)
        .accessibilityIdentifier("scanner-photo")
    }
}

extension UIImage {
    /// A copy at most `maxDimension` on its longest side, for showing, not reading.
    func scannerPreview(maxDimension: CGFloat = 1600) -> UIImage {
        let longest = max(size.width, size.height)
        guard longest > maxDimension, longest > 0 else { return self }
        let scale = maxDimension / longest
        let target = CGSize(width: (size.width * scale).rounded(), height: (size.height * scale).rounded())
        return preparingThumbnail(of: target) ?? self
    }
}

// MARK: - Capture controls

/// The flat bottom half before a photo is taken, while the live camera stands
/// on the top half: take the photo from here (or pick one instead).
struct ScannerCaptureControls: View {
    let title: String
    let message: String
    let accentColor: Color
    let camera: ScannerCameraModel
    let isCapturing: Bool
    let captureTitle: String
    let libraryTitle: String
    var note: String? = nil
    let onCapture: () -> Void
    let onLibrary: () -> Void
    var onFiles: (() -> Void)? = nil
    /// A fourth way in that needs no photo (Enter Bill Manually), with its identifier.
    var manualTitle: String? = nil
    var manualIdentifier: String? = nil
    var onManual: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 20) {
            Spacer(minLength: 0)
            VStack(spacing: 6) {
                Text(title)
                    .font(.app(size: 20, weight: .bold))
                Text(message)
                    .font(.app(size: 15))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 24)

            VStack(spacing: 12) {
                ImageSourceButton(isCapturing ? "Taking Photo…" : captureTitle, systemImage: "camera.fill",
                                  accentColor: accentColor, isPrimary: true, action: onCapture)
                    .disabled(!camera.canCapture || isCapturing)
                    .accessibilityIdentifier("scanner-take-photo")
                ImageSourceButton(libraryTitle, systemImage: "photo.on.rectangle.angled", accentColor: accentColor,
                                  action: onLibrary)
                if let onFiles {
                    ImageSourceButton("Import from Files", systemImage: "folder.fill", accentColor: accentColor,
                                      action: onFiles)
                }
                if let manualTitle, let onManual {
                    ImageSourceButton(manualTitle, systemImage: "square.and.pencil", accentColor: accentColor, action: onManual)
                        .accessibilityIdentifier(manualIdentifier ?? "scanner-manual")
                }
            }
            .padding(.horizontal, 32)

            if let note {
                Label(note, systemImage: "sparkles")
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .readableWidth(520)
    }
}
#endif

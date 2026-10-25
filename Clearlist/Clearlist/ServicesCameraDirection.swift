//
//  ServicesCameraDirection.swift
//  Clearlist
//
//  Which camera a scanner uses. A scanner reads what's in front of the person,
//  so it wants a camera facing away from them: the one that sees what's behind
//  the display they're looking at. On iPhone Duo that changes as the phone
//  opens, closes, part-folds or rotates (content moves between displays), so
//  from iOS 27.1 the scanner asks AVKit's AVCaptureDeviceDirectionCoordinator
//  which cameras face backward from its view and switches when the answer
//  changes. Before iOS 27.1, or until the coordinator first answers, it uses
//  the system's default video camera, as it always did.
//
//  The decision is a pure function, tested without a camera.
//

import AVFoundation

/// A camera as the direction map describes it (an AVCaptureDeviceDescriptor).
nonisolated struct CameraCandidate: Equatable, Sendable {
    let uniqueID: String
    let deviceType: AVCaptureDevice.DeviceType
}

/// What a running scanner should do with its camera.
nonisolated enum ScannerCameraChoice: Equatable, Sendable {
    /// The camera in use still faces away from the person (or there's no
    /// direction information to say otherwise).
    case keepCurrent
    /// Switch to this camera (its unique ID): it faces away and the current one doesn't.
    case switchTo(String)
    /// No camera yet and no direction information: the system's default
    /// video camera, as before iOS 27.1.
    case systemDefault
    /// Every camera faces the person: stop and say so, rather than scan a face.
    case noneFacingAway
}

nonisolated enum CameraDirection {
    /// Best first for reading paper and barcodes up close: the virtual
    /// multi-camera devices (they switch lenses to keep a close label in
    /// focus), then the single cameras.
    static let scanningPreference: [AVCaptureDevice.DeviceType] = [
        .builtInTripleCamera,
        .builtInDualWideCamera,
        .builtInDualCamera,
        .builtInWideAngleCamera,
        .builtInUltraWideCamera,
        .builtInTelephotoCamera,
    ]

    /// The camera a scanner should use.
    /// - Parameters:
    ///   - facingAway: the cameras facing backward from the scanner's view
    ///     (the direction map's backward-facing descriptors), or nil when there's
    ///     no map: before iOS 27.1, or before the coordinator first answers.
    ///   - current: the unique ID of the camera in use, if any.
    static func choice(
        facingAway: [CameraCandidate]?,
        current: String?,
        preference: [AVCaptureDevice.DeviceType] = scanningPreference
    ) -> ScannerCameraChoice {
        guard let facingAway else { return current == nil ? .systemDefault : .keepCurrent }
        // Keep a camera that still faces away: no flicker when an unrelated camera changes.
        if let current, facingAway.contains(where: { $0.uniqueID == current }) { return .keepCurrent }
        guard let best = best(of: facingAway, preference: preference) else { return .noneFacingAway }
        return .switchTo(best.uniqueID)
    }

    /// The candidate whose type comes first in `preference`; types not listed
    /// (a new kind of camera) come after, in the map's order.
    static func best(of candidates: [CameraCandidate], preference: [AVCaptureDevice.DeviceType]) -> CameraCandidate? {
        candidates.enumerated().min { lhs, rhs in
            let left = preference.firstIndex(of: lhs.element.deviceType) ?? preference.count
            let right = preference.firstIndex(of: rhs.element.deviceType) ?? preference.count
            return left == right ? lhs.offset < rhs.offset : left < right
        }?.element
    }
}

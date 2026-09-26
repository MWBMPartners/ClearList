//
//  ServicesReceiptPhotoDetector.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

#if canImport(UIKit)
import Foundation
import Combine
import SwiftUI
import Photos
import Vision
import UIKit

// MARK: - Receipt Photo Detector

@MainActor
final class ReceiptPhotoDetector: ObservableObject {

    @Published var detectedImage: UIImage?
    @Published var detectedAssetIdentifier: String?
    @Published var showBanner = false

    private static let dismissedPhotosKey = "clearlist.dismissedReceiptPhotos"
    private static let lastDetectionDateKey = "clearlist.lastReceiptDetectionDate"
    private static let consecutiveDismissalsKey = "clearlist.receiptDismissalCount"

    private var hasRunThisLaunch = false
    private var scanTask: Task<Void, Never>?
    private var scanGeneration = UUID()

    private var isEnabled: Bool {
        UserDefaults.standard.bool(forKey: "clearlist.autoDetectReceipts")
    }

    // MARK: Scan

    /// Call once per app launch (e.g. from `.task {}` in HomeView).
    func scanRecentPhotosIfNeeded(force: Bool = false) {
        guard isEnabled, !hasRunThisLaunch else { return }
        hasRunThisLaunch = true

        // Rate limiting: after 5 consecutive dismissals, only scan once per week
        let dismissCount = UserDefaults.standard.integer(forKey: Self.consecutiveDismissalsKey)
        if !force, let lastDate = UserDefaults.standard.object(forKey: Self.lastDetectionDateKey) as? Date {
            let minInterval: TimeInterval = dismissCount >= 5
                ? 7 * 24 * 3600   // once per week
                : 24 * 3600       // once per day
            guard Date.now.timeIntervalSince(lastDate) >= minInterval else { return }
        }

        let generation = scanGeneration
        scanTask = Task { [weak self] in
            guard let self else { return }
            await self.performScan(generation: generation)
        }
    }

    /// Settings changes take effect immediately, including while a Photos
    /// authorization request or image download is still awaiting its result.
    func preferenceDidChange(isEnabled enabled: Bool) {
        scanTask?.cancel()
        scanTask = nil
        scanGeneration = UUID()
        hasRunThisLaunch = false
        if enabled {
            scanRecentPhotosIfNeeded(force: true)
        } else {
            showBanner = false
            detectedImage = nil
            detectedAssetIdentifier = nil
        }
    }

    private func canContinue(_ generation: UUID) -> Bool {
        isEnabled && !Task.isCancelled && generation == scanGeneration
    }

    private func performScan(generation: UUID) async {
        guard canContinue(generation) else { return }
        var status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        if status == .notDetermined {
            status = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        }
        guard canContinue(generation), status == .authorized || status == .limited else { return }

        let sevenDaysAgo = Calendar.current.date(byAdding: .day, value: -7, to: .now) ?? .now
        let dismissed = dismissedIdentifiers

        let options = PHFetchOptions()
        options.predicate = NSPredicate(format: "creationDate >= %@", sevenDaysAgo as NSDate)
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        options.fetchLimit = 20

        let assets = PHAsset.fetchAssets(with: .image, options: options)
        let assetsArray: [PHAsset] = {
            var arr: [PHAsset] = []
            assets.enumerateObjects { asset, _, _ in
                arr.append(asset)
            }
            return arr
        }()

        for asset in assetsArray {
            guard canContinue(generation) else { return }
            guard !dismissed.contains(asset.localIdentifier) else { continue }

            if let image = await loadImage(for: asset) {
                guard canContinue(generation) else { return }
                let isReceipt = await classifyAsReceipt(image: image)
                guard canContinue(generation) else { return }
                if isReceipt {
                    UserDefaults.standard.set(Date.now, forKey: Self.lastDetectionDateKey)
                    detectedImage = image
                    detectedAssetIdentifier = asset.localIdentifier
                    showBanner = true
                    return
                }
            }
        }
    }

    // MARK: User Actions

    func dismissDetected() {
        guard let id = detectedAssetIdentifier else { return }
        var dismissed = dismissedIdentifiers
        dismissed.insert(id)
        saveDismissedIdentifiers(dismissed)

        let count = UserDefaults.standard.integer(forKey: Self.consecutiveDismissalsKey)
        UserDefaults.standard.set(count + 1, forKey: Self.consecutiveDismissalsKey)

        withAnimation {
            showBanner = false
            detectedImage = nil
            detectedAssetIdentifier = nil
        }
    }

    func acceptDetected() {
        UserDefaults.standard.set(0, forKey: Self.consecutiveDismissalsKey)

        if let id = detectedAssetIdentifier {
            var dismissed = dismissedIdentifiers
            dismissed.insert(id)
            saveDismissedIdentifiers(dismissed)
        }

        withAnimation {
            showBanner = false
        }
    }

    // MARK: Classification

    private func classifyAsReceipt(image: UIImage) async -> Bool {
        guard let cgImage = image.cgImage else { return false }

        return await withCheckedContinuation { continuation in
            let request = VNRecognizeTextRequest { request, error in
                guard error == nil,
                      let observations = request.results as? [VNRecognizedTextObservation] else {
                    continuation.resume(returning: false)
                    return
                }

                let allText = observations.compactMap { $0.topCandidates(1).first?.string }
                let joined = allText.joined(separator: " ").lowercased()

                let receiptKeywords = ["total", "subtotal", "vat", "tax", "change", "cash", "card",
                                       "receipt", "items", "qty", "price"]
                let currencyPattern = joined.contains("£") || joined.contains("gbp")
                let keywordHits = receiptKeywords.filter { joined.contains($0) }.count

                // Heuristic: at least 3 keyword matches AND currency detected
                let isReceipt = keywordHits >= 3 && currencyPattern
                continuation.resume(returning: isReceipt)
            }

            request.recognitionLevel = .fast
            request.recognitionLanguages = ["en-GB", "en"]
            request.usesLanguageCorrection = false

            let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
            do {
                try handler.perform([request])
            } catch {
                continuation.resume(returning: false)
            }
        }
    }

    // MARK: Image Loading

    private func loadImage(for asset: PHAsset) async -> UIImage? {
        await withCheckedContinuation { continuation in
            let options = PHImageRequestOptions()
            options.isSynchronous = false
            options.deliveryMode = .highQualityFormat
            options.resizeMode = .exact

            let size = CGSize(width: 1200, height: 1200)
            PHImageManager.default().requestImage(
                for: asset,
                targetSize: size,
                contentMode: .aspectFit,
                options: options
            ) { image, _ in
                continuation.resume(returning: image)
            }
        }
    }

    // MARK: Dismissed Photos Persistence

    private var dismissedIdentifiers: Set<String> {
        Set(UserDefaults.standard.stringArray(forKey: Self.dismissedPhotosKey) ?? [])
    }

    private func saveDismissedIdentifiers(_ set: Set<String>) {
        UserDefaults.standard.set(Array(set), forKey: Self.dismissedPhotosKey)
    }
}
#endif

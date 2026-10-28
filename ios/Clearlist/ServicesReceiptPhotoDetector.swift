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

// MARK: - One-Shot Flag

/// True for exactly the first `claim()`, from any thread.
nonisolated final class OneShotFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var claimed = false

    func claim() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !claimed else { return false }
        claimed = true
        return true
    }
}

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
        recordDismissed(id)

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
            recordDismissed(id)
        }

        withAnimation {
            showBanner = false
        }
    }

    // MARK: Classification

    private func classifyAsReceipt(image: UIImage) async -> Bool {
        let lines = await ReceiptScannerService.recogniseText(in: image, level: .fast)
        return Self.looksLikeReceipt(lines.map(\.text))
    }

    /// Heuristic: at least 3 receipt keywords AND a currency marker (pounds, or the
    /// chosen currency's symbol or code).
    static func looksLikeReceipt(_ lines: [String], currencyMarkers: Set<String>? = nil) -> Bool {
        let joined = lines.joined(separator: " ").lowercased()
        let receiptKeywords = ["total", "subtotal", "vat", "tax", "change", "cash", "card",
                               "receipt", "items", "qty", "price"]
        let markers = currencyMarkers ?? activeCurrencyMarkers
        let hasCurrency = markers.contains { !$0.isEmpty && joined.contains($0) }
        let keywordHits = receiptKeywords.filter { joined.contains($0) }.count
        return keywordHits >= 3 && hasCurrency
    }

    static var activeCurrencyMarkers: Set<String> {
        let code = CurrencyFormat.currencyCode
        return currencyMarkers(code: code, symbol: CurrencyFormat.symbol(for: code, locale: .current))
    }

    /// Lowercased markers for a currency: "£"/"gbp" always (the app's home currency), plus
    /// the code, the symbol and its bare sign ("US$" is printed "$" on receipts).
    static func currencyMarkers(code: String, symbol: String) -> Set<String> {
        let bareSign = symbol.filter { !$0.isLetter && !$0.isWhitespace }
        return Set(["£", "gbp", code.lowercased(), symbol.lowercased(), bareSign].filter { !$0.isEmpty })
    }

    // MARK: Image Loading

    private func loadImage(for asset: PHAsset) async -> UIImage? {
        await withCheckedContinuation { continuation in
            let options = PHImageRequestOptions()
            options.isSynchronous = false
            options.deliveryMode = .highQualityFormat
            options.resizeMode = .exact

            // `.highQualityFormat` documents a single callback; resuming a continuation
            // twice traps, so a second delivery is ignored rather than trusted.
            let resumed = OneShotFlag()
            let size = CGSize(width: 1200, height: 1200)
            PHImageManager.default().requestImage(
                for: asset,
                targetSize: size,
                contentMode: .aspectFit,
                options: options
            ) { image, _ in
                guard resumed.claim() else { return }
                continuation.resume(returning: image)
            }
        }
    }

    // MARK: Dismissed Photos Persistence

    /// Upper bound on remembered dismissals. The scan window is only 7 days / 20
    /// photos, so a few hundred is ample; capping stops unbounded growth.
    private static let maxDismissedIdentifiers = 300

    private var dismissedIdentifiers: Set<String> {
        Set(UserDefaults.standard.stringArray(forKey: Self.dismissedPhotosKey) ?? [])
    }

    /// Appends an id as most-recent (newest last) and trims the oldest beyond the
    /// cap, so pruning can never drop a recently dismissed/accepted photo.
    private func recordDismissed(_ id: String) {
        var ordered = UserDefaults.standard.stringArray(forKey: Self.dismissedPhotosKey) ?? []
        ordered.removeAll { $0 == id }
        ordered.append(id)
        if ordered.count > Self.maxDismissedIdentifiers {
            ordered.removeFirst(ordered.count - Self.maxDismissedIdentifiers)
        }
        UserDefaults.standard.set(ordered, forKey: Self.dismissedPhotosKey)
    }
}
#endif

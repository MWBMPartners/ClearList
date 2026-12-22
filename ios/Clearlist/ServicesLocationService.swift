//
//  ServicesLocationService.swift
//  Clearlist
//
//  Manages CLLocationManager for geo-fenced store detection.
//  Sends a local notification when the user arrives at a saved store.
//

import Foundation
import SwiftData
import Combine

#if canImport(UIKit)
import CoreLocation
import UserNotifications

/// The permission prompts and one-shot fix a `CLLocationManager` gives, so tests never touch real access.
@MainActor
protocol LocationAccess {
    var status: CLAuthorizationStatus { get }
    func requestWhenInUse()
    func requestAlways()
    func requestLocation()
}

@MainActor
struct SystemLocationAccess: LocationAccess {
    let manager: CLLocationManager
    var status: CLAuthorizationStatus { manager.authorizationStatus }
    func requestWhenInUse() { manager.requestWhenInUseAuthorization() }
    func requestAlways() { manager.requestAlwaysAuthorization() }
    func requestLocation() { manager.requestLocation() }
}

@MainActor
final class LocationService: NSObject, ObservableObject {

    static let shared = LocationService()

    private let locationManager = CLLocationManager()
    private let access: LocationAccess
    @Published var authorizationStatus: CLAuthorizationStatus = .notDetermined

    /// The latest fix Core Location holds (kept fresh by `refreshCurrentLocation`).
    var currentLocation: CLLocation? { locationManager.location }

    /// iOS offers the Always upgrade prompt once; after that only Settings can grant it.
    private static let requestedAlwaysKey = "clearlist.location.requestedAlways"

    /// Callers waiting for the one-shot fix in flight; each is called exactly once.
    private var locationCompletions: [(CLLocation?) -> Void] = []
    private var modelContext: ModelContext?
    /// Set while permission was asked only to note where a photo is taken: that never leads to asking for Always.
    private var whenInUseOnly = false

    override private init() {
        access = SystemLocationAccess(manager: locationManager)
        super.init()
        locationManager.delegate = self
        locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        authorizationStatus = access.status
    }

    /// A service whose permission prompts and fixes go through `access` (tests).
    init(access: LocationAccess) {
        self.access = access
        super.init()
        authorizationStatus = access.status
    }

    func configure(with context: ModelContext) {
        self.modelContext = context
    }

    // MARK: - Authorization

    private func requestAlwaysAuthorization() {
        UserDefaults.standard.set(true, forKey: Self.requestedAlwaysKey)
        access.requestAlways()
    }

    /// Region monitoring only wakes the app with Always access, and the
    /// arrival alert needs notification permission.
    func enableArrivalAlerts() {
        whenInUseOnly = false
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        if authorizationStatus == .notDetermined {
            access.requestWhenInUse()
        } else {
            requestAlwaysAuthorization()
        }
    }

    var isAuthorized: Bool {
        authorizationStatus == .authorizedWhenInUse || authorizationStatus == .authorizedAlways
    }

    var canSendArrivalAlerts: Bool { authorizationStatus == .authorizedAlways }

    /// Denied or restricted: iOS won't ask again, only Settings can grant access.
    var isDenied: Bool { authorizationStatus == .denied || authorizationStatus == .restricted }

    /// Arrival alerts can now only be turned on in Settings.
    var arrivalAlertsNeedSettings: Bool {
        isDenied || (authorizationStatus == .authorizedWhenInUse
                     && UserDefaults.standard.bool(forKey: Self.requestedAlwaysKey))
    }

    /// Asks for While Using access, for location at capture, when the person turns that on.
    func requestCapturePermission() {
        guard authorizationStatus == .notDetermined else { return }
        whenInUseOnly = true
        access.requestWhenInUse()
    }

    // MARK: - Geofencing

    /// Register geofences for all saved stores (max 20).
    func registerGeofences() {
        guard let context = modelContext else { return }
        let stores = (try? context.fetch(FetchDescriptor<StoreLocation>(
            sortBy: [SortDescriptor(\StoreLocation.lastVisitedAt, order: .reverse)]
        ))) ?? []

        // Clear existing monitored regions
        for region in locationManager.monitoredRegions {
            locationManager.stopMonitoring(for: region)
        }

        // Register up to 20 (CLLocationManager limit). A synced store with an impossible
        // coordinate or radius is skipped rather than handed to Core Location.
        let monitorable = stores.filter { store in
            CLLocationCoordinate2DIsValid(CLLocationCoordinate2D(latitude: store.latitude, longitude: store.longitude))
                && store.radius.isFinite && store.radius > 0
        }
        for store in monitorable.prefix(20) {
            let region = CLCircularRegion(
                center: CLLocationCoordinate2D(latitude: store.latitude, longitude: store.longitude),
                radius: min(store.radius, locationManager.maximumRegionMonitoringDistance),
                identifier: store.id.uuidString
            )
            region.notifyOnEntry = true
            region.notifyOnExit = false
            locationManager.startMonitoring(for: region)
        }
    }

    // MARK: - Current Location

    /// Request a one-shot location fix, asking for access first if it was never
    /// requested. Completes with nil when access is refused or the fix fails.
    func requestCurrentLocation(completion: @escaping (CLLocation?) -> Void) {
        // A caller asking while another fix is in flight shares it instead of
        // replacing (and silently dropping) the earlier caller.
        locationCompletions.append(completion)
        if authorizationStatus == .notDetermined {
            access.requestWhenInUse()
        } else if isAuthorized {
            access.requestLocation()
        } else {
            // Denied/restricted: answer now rather than relying on a failure
            // callback, so a caller (e.g. "Save Store Location?") never hangs.
            finishLocationRequest(nil)
        }
    }

    /// Asks for a fresh one-shot fix when a shopping trip starts, so the
    /// post-shopping "Save Store Location?" check reads a recent `currentLocation`.
    func refreshCurrentLocation() {
        guard isAuthorized else { return }
        access.requestLocation()
    }

    /// Answers every waiting caller once. Cleared before they run, so a completion that
    /// starts another request isn't lost.
    private func finishLocationRequest(_ location: CLLocation?) {
        let completions = locationCompletions
        locationCompletions = []
        completions.forEach { $0(location) }
    }

    // MARK: - Store Management

    /// Save a new store at the given location.
    func saveStore(name: String, location: CLLocation, linkedListID: UUID?) {
        guard let context = modelContext else { return }
        let store = StoreLocation(
            name: name,
            latitude: location.coordinate.latitude,
            longitude: location.coordinate.longitude,
            linkedListID: linkedListID
        )
        context.insert(store)
        registerGeofences()
    }

    /// Check whether a saved store is within `distance` metres of a location.
    func nearbyStore(for location: CLLocation, within distance: Double = 200) -> StoreLocation? {
        guard let context = modelContext else { return nil }
        let stores = (try? context.fetch(FetchDescriptor<StoreLocation>())) ?? []
        return stores.first { store in
            let storeLocation = CLLocation(latitude: store.latitude, longitude: store.longitude)
            return location.distance(from: storeLocation) <= distance
        }
    }

    // MARK: - Notification

    private func sendStoreArrivalNotification(storeName: String, listName: String?, listID: UUID?) {
        let content = UNMutableNotificationContent()
        content.title = "You're at \(storeName)"
        content.body = listName.map { "Start shopping for \($0)?" } ?? "Time to start shopping?"
        content.sound = .default

        if let listID {
            content.userInfo = ["listID": listID.uuidString]
        }

        let request = UNNotificationRequest(
            identifier: "storeArrival-\(storeName)",
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(request)
    }

    // MARK: - Private

    private func handleRegionEntry(regionID: String) {
        guard let context = modelContext,
              let storeID = UUID(uuidString: regionID) else { return }

        let descriptor = FetchDescriptor<StoreLocation>(
            predicate: #Predicate<StoreLocation> { $0.id == storeID }
        )
        guard let store = (try? context.fetch(descriptor))?.first else { return }
        // GPS jitter at the fence edge can re-trigger entry within minutes.
        let recentlyAlerted = store.lastVisitedAt.map { Date().timeIntervalSince($0) < 2 * 3600 } ?? false
        store.lastVisitedAt = .now
        // Saved now: a region entry usually relaunches the app in the background, and an
        // unsaved visit would be lost with the process — re-alerting on the next entry.
        try? context.save()
        guard !recentlyAlerted else { return }

        // Find linked list name
        var listName: String?
        if let linkedID = store.linkedListID {
            let listDescriptor = FetchDescriptor<ClearList>(
                predicate: #Predicate<ClearList> { $0.id == linkedID }
            )
            listName = (try? context.fetch(listDescriptor))?.first(where: { $0.isVisibleToCurrentAccount })?.name
        }

        sendStoreArrivalNotification(
            storeName: store.name,
            listName: listName,
            listID: store.linkedListID
        )
    }
}

// MARK: - CLLocationManagerDelegate

extension LocationService: CLLocationManagerDelegate {
    // Delegate callbacks copy out plain values; the manager itself is only used on the
    // main actor, through `locationManager`.

    nonisolated func locationManager(_ manager: CLLocationManager, didEnterRegion region: CLRegion) {
        guard region is CLCircularRegion else { return }
        let regionID = region.identifier
        Task { @MainActor in
            handleRegionEntry(regionID: regionID)
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            let previous = authorizationStatus
            authorizationStatus = status
            switch authorizationStatus {
            case .authorizedAlways:
                registerGeofences()
            case .authorizedWhenInUse where previous == .notDetermined && !whenInUseOnly:
                // iOS only offers Always as a second, separate prompt.
                requestAlwaysAuthorization()
            default:
                break
            }
            // A fix requested before access was decided.
            guard !locationCompletions.isEmpty else { return }
            if isAuthorized {
                access.requestLocation()
            } else if authorizationStatus != .notDetermined {
                finishLocationRequest(nil)
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        let latest = locations.last
        Task { @MainActor in
            finishLocationRequest(latest)
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            finishLocationRequest(nil)
        }
    }
}

#else

// macOS stub — CoreLocation not available for Designed for iPad builds.
@MainActor
final class LocationService: ObservableObject {
    static let shared = LocationService()
    @Published var authorizationStatus: Int = 0
    var currentLocation: Any? { nil }
    var isAuthorized: Bool { false }
    var isDenied: Bool { false }
    func requestCapturePermission() {}
    var arrivalAlertsNeedSettings: Bool { false }
    func configure(with context: ModelContext) {}
    func enableArrivalAlerts() {}
    var canSendArrivalAlerts: Bool { false }
    func registerGeofences() {}
    func requestCurrentLocation(completion: @escaping (Any?) -> Void) { completion(nil) }
    func refreshCurrentLocation() {}
    func saveStore(name: String, location: Any, linkedListID: UUID?) {}
}

#endif

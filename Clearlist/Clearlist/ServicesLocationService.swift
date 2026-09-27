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

@MainActor
final class LocationService: NSObject, ObservableObject {

    static let shared = LocationService()

    private let locationManager = CLLocationManager()
    @Published var authorizationStatus: CLAuthorizationStatus = .notDetermined

    /// The latest fix Core Location holds (kept fresh by `refreshCurrentLocation`).
    var currentLocation: CLLocation? { locationManager.location }

    /// iOS offers the Always upgrade prompt once; after that only Settings can grant it.
    private static let requestedAlwaysKey = "clearlist.location.requestedAlways"

    /// Set when a one-shot location request completes.
    private var locationCompletion: ((CLLocation?) -> Void)?
    private var modelContext: ModelContext?

    override private init() {
        super.init()
        locationManager.delegate = self
        locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        authorizationStatus = locationManager.authorizationStatus
    }

    func configure(with context: ModelContext) {
        self.modelContext = context
    }

    // MARK: - Authorization

    func requestWhenInUseAuthorization() {
        locationManager.requestWhenInUseAuthorization()
    }

    func requestAlwaysAuthorization() {
        UserDefaults.standard.set(true, forKey: Self.requestedAlwaysKey)
        locationManager.requestAlwaysAuthorization()
    }

    /// Region monitoring only wakes the app with Always access, and the
    /// arrival alert needs notification permission.
    func enableArrivalAlerts() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        if authorizationStatus == .notDetermined {
            locationManager.requestWhenInUseAuthorization()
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

        // Register up to 20 (CLLocationManager limit)
        for store in stores.prefix(20) {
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
        locationCompletion = completion
        if authorizationStatus == .notDetermined {
            locationManager.requestWhenInUseAuthorization()
        } else {
            locationManager.requestLocation()
        }
    }

    /// Asks for a fresh one-shot fix when a shopping trip starts, so the
    /// post-shopping "Save Store Location?" check reads a recent `currentLocation`.
    func refreshCurrentLocation() {
        guard isAuthorized else { return }
        locationManager.requestLocation()
    }

    private func finishLocationRequest(_ location: CLLocation?) {
        locationCompletion?(location)
        locationCompletion = nil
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
    nonisolated func locationManager(_ manager: CLLocationManager, didEnterRegion region: CLRegion) {
        guard let circularRegion = region as? CLCircularRegion else { return }
        Task { @MainActor in
            handleRegionEntry(regionID: circularRegion.identifier)
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            let previous = authorizationStatus
            authorizationStatus = manager.authorizationStatus
            switch authorizationStatus {
            case .authorizedAlways:
                registerGeofences()
            case .authorizedWhenInUse where previous == .notDetermined:
                // iOS only offers Always as a second, separate prompt.
                requestAlwaysAuthorization()
            default:
                break
            }
            // A fix requested before access was decided.
            guard locationCompletion != nil else { return }
            if isAuthorized {
                manager.requestLocation()
            } else if authorizationStatus != .notDetermined {
                finishLocationRequest(nil)
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in
            finishLocationRequest(locations.last)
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
    var arrivalAlertsNeedSettings: Bool { false }
    func configure(with context: ModelContext) {}
    func requestWhenInUseAuthorization() {}
    func requestAlwaysAuthorization() {}
    func enableArrivalAlerts() {}
    var canSendArrivalAlerts: Bool { false }
    func registerGeofences() {}
    func requestCurrentLocation(completion: @escaping (Any?) -> Void) { completion(nil) }
    func refreshCurrentLocation() {}
    func saveStore(name: String, location: Any, linkedListID: UUID?) {}
}

#endif

//
//  ClearlistApp.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine

#if canImport(UIKit)
import UserNotifications

class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        // A store-arrival relaunch delivers its region event to the location
        // manager, which must exist (with a context) before any view appears.
        LocationService.shared.configure(with: ClearlistApp.sharedModelContainer.mainContext)
        // Smart Inbox: listens for a rejected capture key (nothing is read or sent until smart filing is on).
        InboxStore.shared.start()
        // Smart Inbox: no capture is running at launch, so any temporary copy an earlier one left goes (P1-L6).
        DispatchQueue.global(qos: .utility).async {
            InboxCaptureTemp.sweep()
            // Guest-mode captures (kept on the device, never sent) are removed; none is made any more (P1-L16).
            try? InboxOutbox.appGroup()?.removeAccountData(scope: InboxOutbox.guestScope)
        }
        // Smart Inbox: the background pull of inbox state (BGAppRefresh), registered before launch finishes.
        InboxBackgroundRefresh.register()
        return true
    }

    /// Smart Inbox: the system relaunches the app to deliver results of a background upload (the app's own or a
    /// share extension's); the session is recreated and `completionHandler` runs once its events are handled.
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        if !InboxUploader.handleBackgroundEvents(identifier: identifier, completion: completionHandler) { completionHandler() }
    }

    /// Smart Inbox: each time the app comes to the foreground it sends what the outbox is holding and reads the
    /// inbox's state (only once smart filing is on). A SwiftUI app has scenes, so UIKit never calls
    /// `applicationDidBecomeActive`; `ContentView` calls this when its scene phase turns active.
    static func inboxForeground() {
        let scope = try? AppGroupService.activeAccountScope()
        InboxUploader.drainOnForeground(scope: scope)
        InboxStore.foregroundIfEnabled(scope: scope)
    }

    /// Travel times answered a moment ago are written before the app is suspended or ends.
    func applicationDidEnterBackground(_ application: UIApplication) {
        TravelCache.flushAll()
        InboxBackgroundRefresh.schedule()
    }
    func applicationWillTerminate(_ application: UIApplication) { TravelCache.flushAll() }

    /// Shared-list alerts reach this device through this token.
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        ListAlerts.shared.didRegister(deviceToken: deviceToken)
    }

    /// No token (simulator, no network): alerts simply don't arrive; nothing else changes.
    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {}
}

extension AppDelegate: UNUserNotificationCenterDelegate {
    /// Store-arrival and shared-list alerts still show while Clearlist is open.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    /// Tapping a store-arrival or shared-list alert opens its list (HomeView observes the key). A bill
    /// alert (M7 §4.3) also names its bill, which the list's screen opens once its bills are loaded; a
    /// payment's alert (M8 §9.10) names its payment, whose Balances screen and prompt open; a "Leave in
    /// 10 min" reminder (M9a §2.6) names the trip day it opens.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse) async {
        // iOS can skip the Notification Service Extension: a tapped alert may still hold its sealed envelope
        // (`e2e`). Open it here, so the tap routes the same; one that won't open routes by its category only.
        let userInfo = PushE2E.routingInfo(response.notification.request.content.userInfo) { PushKeyRing.live.key(forKid: $0) }
        // A cooking timer's alert opens cooking, unless its "Done" was tapped, which marks the step where it is.
        if userInfo[CookingEngine.openKey] != nil {
            if response.actionIdentifier == CookingEngine.doneAction {
                await CookingSurface.shared.control(.done, step: userInfo[CookingEngine.stepKey] as? String)
                return
            }
            await MainActor.run { UserDefaults.standard.set(true, forKey: CookingEngine.openKey) }
            return
        }
        // A date reminder's Snooze or Dismiss: nothing opens, and the reminders are set again.
        if let answer = ReminderResponse(action: response.actionIdentifier, userInfo: userInfo) {
            await ItemReminders.answerAndRefresh(answer)
            return
        }
        // A Smart Inbox digest or urgent alert opens the inbox sheet (it names no list).
        if let inbox = InboxNotifyRoute(userInfo: userInfo) {
            await MainActor.run { inbox.store(in: .standard) }
            return
        }
        guard let route = AlertRoute(userInfo: userInfo) else { return }
        await MainActor.run { route.store(in: .standard) }
    }
}
#endif

/// What a tapped alert asks to open: its list, and its bill (M7 §4.3) or its payment (M8 §9.10, APNs
/// `settlementID`), stored lowercase before the list, so the list's screen finds them once it opens; a
/// leave reminder's trip day (M9a §2.6, `tripStopID` and `tripDay`) is stored before the list too.
nonisolated struct AlertRoute: Equatable, Sendable {
    static let openListKey = "clearlist.openListID"
    static let openBillKey = "clearlist.openBillID"
    static let openSettlementKey = "clearlist.openSettlementID"

    var listID: String
    var billID: String?
    var settlementID: String?
    /// A "Leave in 10 min" reminder's stop and day (M9a §2.6), as it sent them: `TripDayLink.record` checks them.
    var tripStop: String?
    var tripDay: String?

    /// Nil without a list.
    init?(userInfo: [AnyHashable: Any]) {
        guard let listID = userInfo["listID"] as? String else { return nil }
        func id(_ key: String) -> String? { (userInfo[key] as? String).flatMap(UUID.init(uuidString:))?.uuidString.lowercased() }
        self.listID = listID
        billID = id("billID")
        settlementID = id("settlementID")
        tripStop = userInfo["tripStopID"] as? String
        tripDay = userInfo["tripDay"] as? String
    }

    func store(in defaults: UserDefaults) {
        if let billID { defaults.set(billID, forKey: Self.openBillKey) }
        if let settlementID { defaults.set(settlementID, forKey: Self.openSettlementKey) }
        TripDayLink.record(stop: tripStop, day: tripDay, in: defaults)
        defaults.set(listID, forKey: Self.openListKey)
    }
}

/// Which store this launch opened; Settings and the app shell explain a fallback.
enum StoreHealth {
    /// iCloud couldn't open the store; lists stay on this device.
    static let cloudKitFailureKey = "clearlist.cloudKitStoreFailure"
    /// The saved store couldn't be opened; this session runs on a temporary store.
    static let localFailureKey = "clearlist.localStoreFailure"

    static var localStoreFailure: String? { UserDefaults.standard.string(forKey: localFailureKey) }
    /// Nothing changed this session is kept, so the launch pipeline (inbox,
    /// widgets, sync, backup) stays off rather than consume or overwrite real data.
    static var isTemporary: Bool { localStoreFailure != nil }
}

@main
struct ClearlistApp: App {
    #if canImport(UIKit)
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    #endif

    @AppStorage("clearlist.colorScheme") private var colorSchemeRaw = "system"

    /// When true, the user has chosen to skip Supabase auth and use the app local-only.
    /// AI receipt scanning and cloud sync won't work, but the local-first app runs fine.
    @AppStorage("clearlist.skippedAuth") private var hasSkippedAuth = false

    /// Observing the singleton lets the WindowGroup re-evaluate when session changes,
    /// swapping between AuthView ↔ ContentView without any explicit navigation.
    @ObservedObject private var supabase = SupabaseManager.shared

    init() {
        PendingInviteStore.purgeLegacyDefaults()
        CaptureLocationStore.prune()
        AppFonts.register()
        ItemIcons.load()
        Theme.applyChrome()
        StyleStore.mirrorToWidgets()
        #if DEBUG && canImport(UIKit)
        UITestLinkPreviewSeed.seedIfRequested()
        #endif
    }

    private var preferredColorScheme: ColorScheme? {
        switch colorSchemeRaw {
        case "light": return .light
        case "dark":  return .dark
        default:      return nil
        }
    }

    static let sharedModelContainer: ModelContainer = {
        let schema = Schema([
            ClearList.self,
            AppliedInboxOperation.self,
            ListItem.self,
            StoreLayout.self,
            PurchaseHistory.self,
            Receipt.self,
            ReceiptItem.self,
            LoyaltyCard.self,
            HouseholdMember.self,
            TrackedBasket.self,
            TrackedBasketItem.self,
            UserCustomItem.self,
            DetectedTrip.self,
            NutritionCache.self,
            ShoppingPathRecord.self,
            LearnedStoreLayout.self,
            CustomEmojiMapping.self,
            StoreLocation.self,
            Recipe.self,
            // Personal bills (M7 §1.5): new CloudKit record types, so older builds ignore them.
            Bill.self,
            BillLine.self,
            BillParticipant.self,
            BillClaim.self,
            BillSettlement.self,
        ])
        #if DEBUG && canImport(UIKit)
        // The screenshot tour's fixtures never reach the saved store.
        if StyleTour.isOn,
           let memory = try? ModelContainer(for: schema, configurations: [
               ModelConfiguration(schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
           ]) {
            return memory
        }
        #endif
        return openContainer(
            schema: schema,
            cloudKit: ModelConfiguration(schema: schema, isStoredInMemoryOnly: false, cloudKitDatabase: .automatic),
            local: ModelConfiguration(schema: schema, isStoredInMemoryOnly: false, cloudKitDatabase: .none)
        )
    }()

    /// The iCloud store, else the same store on this device only, else — when the
    /// saved store can't be opened at all (a failed migration, a full disk) — a
    /// temporary in-memory store, so the app runs instead of crashing on every
    /// launch. The files on disk are never deleted or replaced. Each fallback is
    /// recorded in `defaults` (see `StoreHealth`) so the app can say so.
    static func openContainer(schema: Schema, cloudKit: ModelConfiguration, local: ModelConfiguration,
                              defaults: UserDefaults = .standard) -> ModelContainer {
        defaults.removeObject(forKey: StoreHealth.cloudKitFailureKey)
        defaults.removeObject(forKey: StoreHealth.localFailureKey)
        do {
            return try ModelContainer(for: schema, configurations: [cloudKit])
        } catch {
            defaults.set(error.localizedDescription, forKey: StoreHealth.cloudKitFailureKey)
        }
        do {
            return try ModelContainer(for: schema, configurations: [local])
        } catch {
            defaults.set(error.localizedDescription, forKey: StoreHealth.localFailureKey)
        }
        do {
            return try ModelContainer(for: schema, configurations: [
                ModelConfiguration(schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
            ])
        } catch {
            // Reached only with an invalid schema, which no stored data can cause.
            fatalError("Could not create an in-memory ModelContainer: \(error)")
        }
    }

    // Activate WatchConnectivity session early so the Watch can receive data.
    private let watchService = WatchConnectivityService.shared

    /// Invite token from `clearlist://joinList?token=…` or
    /// `https://clearl1st.mwbm.io/join?token=…`, else nil. http is not a join.
    /// The token matches `supabase/tests/invite-token-vectors.json`.
    static func joinToken(from url: URL) -> String? {
        guard let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let token = comps.queryItems?.first(where: { $0.name == "token" })?.value,
              let range = token.range(of: "^[A-Za-z0-9_-]{1,200}\\z", options: .regularExpression),
              range.lowerBound == token.startIndex, range.upperBound == token.endIndex
        else { return nil }

        let scheme = url.scheme?.lowercased()
        let host = url.host?.lowercased()
        if scheme == "clearlist", host == "joinlist" { return token }

        let path = url.path.lowercased()
        if scheme == "https", host == "clearl1st.mwbm.io",
           path == "/join" || path.hasPrefix("/join/") {
            return token
        }
        return nil
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if supabase.isAuthenticated || hasSkippedAuth {
                    ContentView()
                        .environmentObject(supabase)
                } else {
                    AuthView(isAppGate: true)
                        // Capture an invite opened while signed out (the join
                        // deep link arrives before ContentView exists). It is
                        // confirmed after sign-in, not joined on its own.
                        .onOpenURL { url in
                            if case .pending(.join(let token, _)) = LinkIntake.parse(url) {
                                PendingInviteStore.store(token)
                            }
                        }
                        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                            guard let url = activity.webpageURL,
                                  case .pending(.join(let token, _)) = LinkIntake.parse(url) else { return }
                            PendingInviteStore.store(token)
                        }
                }
            }
            .id(supabase.accountGeneration)
            #if DEBUG && canImport(UIKit)
            .styleTour()
            #endif
            .preferredColorScheme(preferredColorScheme)
            // The chosen style's type, text colours and accent across every
            // screen and system control (nav links, toggles, text cursors).
            .appStyled()
            #if DEBUG && canImport(UIKit)
            .foldGallery()
            #endif
        }
        .modelContainer(Self.sharedModelContainer)
    }
}

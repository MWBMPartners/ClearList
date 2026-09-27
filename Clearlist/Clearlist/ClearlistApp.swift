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
import CloudKit
import UserNotifications

class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        // A store-arrival relaunch delivers its region event to the location
        // manager, which must exist (with a context) before any view appears.
        LocationService.shared.configure(with: ClearlistApp.sharedModelContainer.mainContext)
        return true
    }

    /// Called by the OS when the user accepts a CloudKit share invitation.
    /// Phase 2: CollaborationService.accept will also create a local ClearList from the shared record.
    func application(_ application: UIApplication,
                     userDidAcceptCloudKitShareWith shareMetadata: CKShare.Metadata) {
        Task {
            try? await CollaborationService.shared.accept(shareMetadata: shareMetadata)
        }
    }
}

extension AppDelegate: UNUserNotificationCenterDelegate {
    /// Tapping a store-arrival alert opens its linked list (HomeView observes the key).
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse) async {
        guard let listID = response.notification.request.content.userInfo["listID"] as? String else { return }
        await MainActor.run { UserDefaults.standard.set(listID, forKey: "clearlist.openListID") }
    }
}
#endif

@main
struct ClearlistApp: App {
    #if canImport(UIKit)
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    #endif

    @AppStorage("clearlist.colorScheme") private var colorSchemeRaw = "system"

    /// When true, the user has chosen to skip Supabase auth and use the app local-only.
    /// AI receipt scanning and cloud sync won't work, but the local-first app runs fine.
    @AppStorage("clearlist.skippedAuth") private var hasSkippedAuth = false

    /// A shared-list invite token captured while signed out (cold launch via an
    /// invite link → AuthView). ContentView redeems it once the user signs in.
    @AppStorage("clearlist.pendingInviteToken") private var pendingInviteToken = ""

    /// Observing the singleton lets the WindowGroup re-evaluate when session changes,
    /// swapping between AuthView ↔ ContentView without any explicit navigation.
    @ObservedObject private var supabase = SupabaseManager.shared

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
        ])
        let modelConfiguration = ModelConfiguration(
            schema: schema,
            isStoredInMemoryOnly: false,
            cloudKitDatabase: .automatic
        )

        do {
            UserDefaults.standard.removeObject(forKey: "clearlist.cloudKitStoreFailure")
            return try ModelContainer(for: schema, configurations: [modelConfiguration])
        } catch {
            // CloudKit container not ready — fall back to local-only storage so the app doesn't crash.
            // Settings reads this so iCloud sync failing is visible instead of silent.
            UserDefaults.standard.set(
                error.localizedDescription,
                forKey: "clearlist.cloudKitStoreFailure"
            )
            print("[ClearlistApp] CloudKit ModelContainer failed: \(error.localizedDescription). Falling back to local storage.")
            let localConfig = ModelConfiguration(
                schema: schema,
                isStoredInMemoryOnly: false,
                cloudKitDatabase: .none
            )
            do {
                return try ModelContainer(for: schema, configurations: [localConfig])
            } catch {
                fatalError("Could not create ModelContainer: \(error)")
            }
        }
    }()

    // Activate WatchConnectivity session early so the Watch can receive data.
    private let watchService = WatchConnectivityService.shared

    /// Invite token from `clearlist://joinList?token=…` or
    /// `https://clearl1st.mwbm.io/join?token=…`, else nil.
    static func joinToken(from url: URL) -> String? {
        guard let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let token = comps.queryItems?.first(where: { $0.name == "token" })?.value,
              !token.isEmpty
        else { return nil }

        let scheme = url.scheme?.lowercased()
        let host = url.host?.lowercased()
        if scheme == "clearlist", host == "joinlist" { return token }

        let path = url.path.lowercased()
        if (scheme == "https" || scheme == "http"), host == "clearl1st.mwbm.io",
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
                    AuthView()
                        // Capture an invite opened while signed out (the join
                        // deep link arrives before ContentView exists); redeemed
                        // after sign-in.
                        .onOpenURL { url in
                            if let token = OutgoingShare.incomingToken(from: url) {
                                pendingInviteToken = token
                            }
                        }
                        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                            guard let url = activity.webpageURL,
                                  let token = OutgoingShare.incomingToken(from: url) else { return }
                            pendingInviteToken = token
                        }
                }
            }
            .id(supabase.accountGeneration)
            .preferredColorScheme(preferredColorScheme)
        }
        .modelContainer(Self.sharedModelContainer)
    }
}

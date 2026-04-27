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

class AppDelegate: NSObject, UIApplicationDelegate {
    /// Called by the OS when the user accepts a CloudKit share invitation.
    /// Phase 2: CollaborationService.accept will also create a local ClearList from the shared record.
    func application(_ application: UIApplication,
                     userDidAcceptCloudKitShareWith shareMetadata: CKShare.Metadata) {
        Task {
            try? await CollaborationService.shared.accept(shareMetadata: shareMetadata)
        }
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

    var sharedModelContainer: ModelContainer = {
        let schema = Schema([
            ClearList.self,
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
            return try ModelContainer(for: schema, configurations: [modelConfiguration])
        } catch {
            // CloudKit container not ready — fall back to local-only storage so the app doesn't crash.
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

    var body: some Scene {
        WindowGroup {
            Group {
                if supabase.isAuthenticated || hasSkippedAuth {
                    ContentView()
                        .environmentObject(supabase)
                } else {
                    AuthView()
                }
            }
            .preferredColorScheme(preferredColorScheme)
            .onOpenURL { url in
                // Capture the URL at app level so it isn't lost if the user is on AuthView.
                // ContentView reads this on appear and clears it after handling.
                PendingDeepLink.shared.url = url
                print("[ClearlistApp] Captured pending deep link: \(url)")
            }
        }
        .modelContainer(sharedModelContainer)
    }
}

/// Holds a pending deep link captured at the app level so that ContentView
/// can handle it once it appears (even if the recipient was on AuthView when
/// the URL arrived, or if the app cold-launched from a URL while unauthenticated).
final class PendingDeepLink: ObservableObject {
    static let shared = PendingDeepLink()
    @Published var url: URL?
    private init() {}

    func consume() -> URL? {
        let u = url
        url = nil
        return u
    }
}

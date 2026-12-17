//
//  AppIntentsShortcutsProvider.swift
//  Clearlist
//
//  Registers all Siri Shortcuts phrases so they appear in the Shortcuts app
//  and respond to voice commands automatically.
//
//  Note: AppShortcut phrases only support AppEntity/AppEnum parameter references,
//  not plain String parameters. Intents with String params (add/check-off) use
//  static phrases — Siri will prompt for the parameter value at invocation time.
//

import AppIntents

struct ClearlistShortcutsProvider: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: AddToGroceryListIntent(),
            phrases: [
                "Add items to my grocery list in \(.applicationName)",
                "Add to my grocery list in \(.applicationName)"
            ],
            shortTitle: "Add to Grocery List",
            systemImageName: "cart.badge.plus"
        )

        AppShortcut(
            intent: ReadGroceryListIntent(),
            phrases: [
                "What's on my grocery list in \(.applicationName)",
                "Read my grocery list in \(.applicationName)",
                "Show my grocery list in \(.applicationName)"
            ],
            shortTitle: "Read Grocery List",
            systemImageName: "list.bullet"
        )

        AppShortcut(
            intent: GroceryCountIntent(),
            phrases: [
                "How many items on my grocery list in \(.applicationName)",
                "Count my grocery list in \(.applicationName)"
            ],
            shortTitle: "Grocery Count",
            systemImageName: "number"
        )

        AppShortcut(
            intent: GrocerySpendingIntent(),
            phrases: [
                "How much did I spend on groceries in \(.applicationName)",
                "My grocery spending in \(.applicationName)"
            ],
            shortTitle: "Grocery Spending",
            systemImageName: "banknote"
        )

        AppShortcut(
            intent: CheckOffItemIntent(),
            phrases: [
                "Check off an item in \(.applicationName)",
                "Mark an item as done in \(.applicationName)"
            ],
            shortTitle: "Check Off Item",
            systemImageName: "checkmark.circle"
        )

        AppShortcut(
            intent: StartShoppingIntent(),
            phrases: [
                "Start shopping in \(.applicationName)",
                "Open shopping mode in \(.applicationName)"
            ],
            shortTitle: "Start Shopping",
            systemImageName: "cart"
        )

        // --- AI Integration Intents (top 4 — Apple limits to 10 total) ---
        // Remaining intents (CheckOffItems, GetListSummary, GetSpendingData,
        // GetItemPriceHistory, GetFullAnalyticsExport, GetNutritionProfile)
        // are still available in the Shortcuts app, just without Siri phrases.

        AppShortcut(
            intent: CreateListIntent(),
            phrases: [
                "Create a new list in \(.applicationName)",
                "Make a list in \(.applicationName)"
            ],
            shortTitle: "Create List",
            systemImageName: "plus.rectangle.on.rectangle"
        )

        AppShortcut(
            intent: ReadListIntent(),
            phrases: [
                "Read a list in \(.applicationName)",
                "What's on my list in \(.applicationName)"
            ],
            shortTitle: "Read List",
            systemImageName: "list.bullet.rectangle"
        )

        AppShortcut(
            intent: GeneratePackingListIntent(),
            phrases: [
                "Pack for a trip in \(.applicationName)",
                "Generate packing list in \(.applicationName)"
            ],
            shortTitle: "Pack for Trip",
            systemImageName: "suitcase.fill"
        )

        // 10th and last App Shortcut (Apple's limit). Smart Inbox capture (S2-06).
        AppShortcut(
            intent: SaveToClearListIntent(),
            phrases: [
                "Save to \(.applicationName)",
                "Save this in \(.applicationName)"
            ],
            shortTitle: "Save to ClearList",
            systemImageName: "tray.and.arrow.down"
        )
    }
}

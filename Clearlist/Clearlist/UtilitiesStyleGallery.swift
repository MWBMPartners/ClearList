//
//  UtilitiesStyleGallery.swift
//  Clearlist
//
//  Debug builds only: `-ClearlistGallery <screen>` fills an empty store with
//  the lists the style designs show and opens `screen`, so each style can be
//  screenshotted in light and dark (`-ClearlistStyle`, `-clearlist.colorScheme`).
//

#if DEBUG
import Foundation
import SwiftData

/// A screen the gallery opens over Lists.
struct GalleryPage: Identifiable {
    let id: String
}

enum StyleGallery {
    /// home, list, item, grocery, shopping, settings, newlist, archive, analytics.
    static let screen: String? = {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-ClearlistGallery"), index + 1 < arguments.count else { return nil }
        return arguments[index + 1]
    }()

    static let lovedName = "Things to do with the LOML"
    static let groceriesName = "Groceries"
    static let aiListName = "Wedding"
    /// Screens for bring-your-own AI agents (run with `-ClearlistAIPreview`).
    static let aiScreens: Set<String> = ["ai", "ailist", "aiitem", "aiconsent", "aiconnect", "aiapps", "aiactivity",
                                         "aihome", "aipaused", "aidone"]

    /// Adds the design's lists once (a store that already has them is left alone).
    static func seedIfNeeded(in context: ModelContext) {
        guard let screen else { return }
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        if aiScreens.contains(screen) {
            // Fresh every launch, so UI tests that answer or retry start from the same states.
            for list in existing where list.name == aiListName { context.delete(list) }
            seedAIList(in: context)
        }
        guard !existing.contains(where: { $0.name == lovedName }) else { return }

        func list(_ name: String, _ emoji: String, _ type: ListType, _ hex: String, pinned: Bool,
                  items: [(String, String, AisleCategory, Bool)], minutesAgo: Double) -> ClearList {
            let list = ClearList(name: name, emoji: emoji, listType: type, accentColorHex: hex, isPinned: pinned)
            AccountDataMigration.bindNewPersonalList(list)
            context.insert(list)
            for (index, item) in items.enumerated() {
                // Items show no emoji unless one was chosen (here, just the ring).
                let row = ListItem(name: item.0, emoji: item.0 == "Get engaged" ? item.1 : "", category: item.2, sortOrder: index)
                row.createdAt = Date(timeIntervalSinceNow: -(minutesAgo + Double(items.count - index)) * 60)
                row.list = list
                context.insert(row)
                if item.3 { row.toggleChecked() }
            }
            list.updatedAt = Date(timeIntervalSinceNow: -minutesAgo * 60)
            return list
        }

        let groceries = list(groceriesName, "🛒", .grocery, "#34C759", pinned: true, items: [
            ("Milk", "🥛", .dairy, false),
            ("Sourdough", "🍞", .bakery, true),
            ("Bananas", "🍌", .produce, true),
            ("Eggs", "🥚", .dairy, true),
        ], minutesAgo: 51)
        _ = list("Generic packing", "🧳", .packing, "#FF9500", pinned: true, items: [], minutesAgo: 60 * 24 * 7)
        _ = list(lovedName, "❤️", .todo, "#FF2D55", pinned: false, items: [
            ("The play that goes wrong", "🎭", .other, false),
            ("South African restaurant", "🍽️", .other, false),
            ("Thailand", "🏝️", .other, false),
            ("Titanique", "🚢", .other, false),
            ("Get engaged", "💍", .other, false),
            ("Picnic in the park", "🧺", .other, false),
            ("Wine tasting", "🍷", .other, false),
            ("Cinema night", "🍿", .other, false),
        ], minutesAgo: 47)
        _ = list("Example", "💼", .general, "#007AFF", pinned: false, items: [
            ("Book the hall", "📅", .other, false),
            ("Order the cake", "🎂", .bakery, false),
            ("Send invites", "✉️", .other, false),
            ("Balloons", "🎈", .other, false),
        ], minutesAgo: 60 * 24 * 180)
        let archived = list("Weekend away", "🏕️", .packing, "#5856D6", pinned: false, items: [
            ("Tent", "⛺️", .other, true),
        ], minutesAgo: 60 * 24 * 30)
        archived.isArchived = true
        CustomEmojiService.saveMapping(itemName: "Get engaged", emoji: "💍", in: context)
        // The starter Groceries is this one: don't seed another.
        UserDefaults.standard.set(groceries.id.uuidString, forKey: "clearlist.nativeGroceryListID")
        try? context.save()
    }

    /// A list an AI agent is working through: an item in every AI state.
    private static func seedAIList(in context: ModelContext) {
        let list = ClearList(name: aiListName, emoji: "💒", listType: .general, accentColorHex: "#AF52DE")
        AccountDataMigration.bindNewPersonalList(list)
        list.aiEnabled = true
        list.aiMode = AIMode.canCompleteAndNote.rawValue
        list.aiBrief = "Short answers with links. Budget about £15k."
        list.aiPaused = screen == "aipaused"
        context.insert(list)
        let rows: [(String, AIStatus, String?, String?)] = [
            ("Find a florist", .done, "**Bloom & Wild Events**, 4.8★, from £900. [Website](https://example.com)\n\nAlso good: Petal Lane (£750).", nil),
            ("Book the venue", .needsInput, nil, "Saturday 14th or Sunday 15th? Both are free at The Old Barn."),
            ("Compare photographers", .working, nil, nil),
            ("Shortlist caterers", .queued, nil, nil),
            ("Order invitations", .failed, "The printer's site needs a login, so I couldn't order. 80 cards would be £96.", nil),
            ("Choose the first dance", .queued, nil, nil),
            ("Compare DJs", .done, "**Soundwave DJs** (£650, 5★) or Mix & Match (£520).", nil),
        ]
        for (index, row) in rows.enumerated() {
            let item = ListItem(name: row.0, sortOrder: index)
            item.createdAt = Date(timeIntervalSinceNow: -Double(60 - index) * 60)
            item.aiStatus = row.1.rawValue
            item.aiResult = row.2
            item.aiQuestion = row.3
            if row.1 != .queued { item.aiClaimedBy = "preview-claude" }
            if row.1 == .done { item.toggleChecked(by: "Claude") }
            item.list = list
            context.insert(item)
        }
        list.updatedAt = Date(timeIntervalSinceNow: -5 * 60)
        try? context.save()
    }

    /// The list `screen` opens, by name.
    static var listName: String? {
        switch screen {
        case "ai", "ailist", "aiitem", "aipaused", "aidone": return aiListName
        case "list", "item", "emoji", "schedule", "event", "shareout", "share", "look": return lovedName
        case "grocery", "shopping", "more", "combine", "recipe": return groceriesName
        default: return nil
        }
    }
}
#endif

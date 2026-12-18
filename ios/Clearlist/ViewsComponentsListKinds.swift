//
//  ViewsComponentsListKinds.swift
//  Clearlist
//
//  The kinds of list people make — groceries, a party, a wedding, a funeral,
//  a move — each with its own icon. A kind is stored as the list's emoji and
//  type, so it syncs as before and older versions, widgets and the Watch still
//  show something sensible; the app draws the icon.
//

import SwiftUI
import SwiftData

// MARK: - Kinds

struct ListKind: Identifiable, Equatable {
    let id: String
    let name: String
    /// SF Symbol drawn on the list's tile.
    let symbol: String
    /// What the list stores (and what widgets and the Watch show).
    let emoji: String
    /// The behaviour behind it: suggestions, shopping mode, purchase history.
    let type: ListType
    /// Its starting colour (one of the colour picker's).
    let colorHex: String
    /// Words in a list's name that suggest this kind.
    let keywords: [String]

    /// In the order the New List sheet shows them.
    static let all: [ListKind] = [
        .init(id: "groceries", name: "Groceries", symbol: "cart", emoji: "🛒", type: .grocery, colorHex: "#34C759",
              keywords: ["groceries", "grocery", "food shop", "supermarket", "weekly shop", "tesco", "sainsbury", "asda", "aldi", "lidl", "waitrose"]),
        .init(id: "shopping", name: "Shopping", symbol: "bag", emoji: "🛍️", type: .grocery, colorHex: "#FF9500",
              keywords: ["shopping", "to buy", "clothes"]),
        .init(id: "todo", name: "To-do", symbol: "checklist", emoji: "✅", type: .todo, colorHex: "#007AFF",
              keywords: ["to do", "to-do", "todo", "tasks", "errands", "jobs"]),
        // A trip (holiday plan M5, docs/plans/designs/M5-trips.md 6.2): its list is created with the itinerary layout.
        // `.general` keeps shopping, packing suggestions and purchase history off. Older builds see a General list.
        .init(id: "trip", name: "Trip", symbol: "signpost.right.and.left", emoji: "🧭", type: .general, colorHex: "#2DD4BF",
              keywords: ["itinerary", "road trip", "city break", "interrail", "tour"]),
        .init(id: "activities", name: "Activities", symbol: "map", emoji: "🗺️", type: .todo, colorHex: "#FF6B6B",
              keywords: ["things to do", "activities", "plans", "bucket list", "days out", "ideas"]),
        .init(id: "date", name: "Date ideas", symbol: "heart", emoji: "❤️", type: .todo, colorHex: "#FF2D55",
              keywords: ["date", "loml", "anniversary", "valentine", "romantic"]),
        .init(id: "party", name: "Party", symbol: "party.popper", emoji: "🎉", type: .general, colorHex: "#AF52DE",
              keywords: ["party", "bbq", "barbecue", "celebration", "hosting"]),
        .init(id: "birthday", name: "Birthday", symbol: "birthday.cake", emoji: "🎂", type: .general, colorHex: "#FF6B6B",
              keywords: ["birthday", "bday"]),
        .init(id: "dinner", name: "Dinner party", symbol: "wineglass", emoji: "🍷", type: .grocery, colorHex: "#AF52DE",
              keywords: ["dinner party", "dinner", "supper", "drinks"]),
        .init(id: "wedding", name: "Wedding", symbol: "heart.circle", emoji: "💒", type: .todo, colorHex: "#FF2D55",
              keywords: ["wedding", "engagement", "hen do", "stag do", "bride", "groom"]),
        .init(id: "funeral", name: "Funeral", symbol: "bird", emoji: "🕊️", type: .todo, colorHex: "#636366",
              keywords: ["funeral", "memorial", "wake", "celebration of life"]),
        .init(id: "baby", name: "Baby", symbol: "stroller", emoji: "👶", type: .general, colorHex: "#2DD4BF",
              keywords: ["baby", "nursery", "newborn", "maternity", "hospital bag"]),
        .init(id: "family", name: "Family", symbol: "figure.and.child.holdinghands", emoji: "👨‍👩‍👧", type: .todo, colorHex: "#FF9500",
              keywords: ["family", "kids", "children", "school run"]),
        .init(id: "christmas", name: "Christmas", symbol: "tree", emoji: "🎄", type: .gift, colorHex: "#34C759",
              keywords: ["christmas", "xmas", "advent"]),
        .init(id: "gifts", name: "Gift ideas", symbol: "gift", emoji: "🎁", type: .gift, colorHex: "#FF2D55",
              keywords: ["gift", "gifts", "present", "presents"]),
        .init(id: "wishlist", name: "Wish list", symbol: "star", emoji: "⭐️", type: .gift, colorHex: "#FFCC00",
              keywords: ["wish list", "wishlist", "wants"]),
        .init(id: "event", name: "Event", symbol: "calendar", emoji: "📅", type: .todo, colorHex: "#5856D6",
              keywords: ["event", "conference", "meeting", "concert", "festival"]),
        .init(id: "packing", name: "Packing", symbol: "suitcase", emoji: "🧳", type: .packing, colorHex: "#5856D6",
              keywords: ["packing", "pack"]),
        .init(id: "travel", name: "Travel", symbol: "airplane", emoji: "✈️", type: .packing, colorHex: "#007AFF",
              keywords: ["trip", "travel", "flight", "abroad"]),
        .init(id: "holiday", name: "Holiday", symbol: "beach.umbrella", emoji: "🏖️", type: .packing, colorHex: "#FF9500",
              keywords: ["holiday", "vacation", "beach", "getaway"]),
        .init(id: "camping", name: "Camping", symbol: "tent", emoji: "🏕️", type: .packing, colorHex: "#34C759",
              keywords: ["camping", "camp", "hike", "hiking"]),
        .init(id: "moving", name: "Moving house", symbol: "shippingbox", emoji: "📦", type: .todo, colorHex: "#FF9500",
              keywords: ["moving", "move house", "removals", "new house", "new flat"]),
        .init(id: "home", name: "Home", symbol: "house", emoji: "🏠", type: .todo, colorHex: "#007AFF",
              keywords: ["home", "house", "flat", "apartment"]),
        .init(id: "diy", name: "DIY", symbol: "hammer", emoji: "🔨", type: .todo, colorHex: "#636366",
              keywords: ["diy", "renovation", "repairs", "decorating", "fix"]),
        .init(id: "cleaning", name: "Cleaning", symbol: "bubbles.and.sparkles", emoji: "🧹", type: .todo, colorHex: "#2DD4BF",
              keywords: ["cleaning", "clean", "chores", "housework", "laundry"]),
        .init(id: "garden", name: "Garden", symbol: "leaf", emoji: "🌿", type: .todo, colorHex: "#34C759",
              keywords: ["garden", "gardening", "plants", "allotment"]),
        .init(id: "pets", name: "Pets", symbol: "pawprint", emoji: "🐾", type: .general, colorHex: "#FF9500",
              keywords: ["pet", "pets", "dog", "cat", "puppy", "kitten", "vet"]),
        .init(id: "meals", name: "Meal plan", symbol: "fork.knife", emoji: "🍽️", type: .grocery, colorHex: "#FF6B6B",
              keywords: ["meal", "meals", "recipes", "cooking", "menu", "lunches"]),
        .init(id: "health", name: "Health", symbol: "cross.case", emoji: "🏥", type: .general, colorHex: "#FF2D55",
              keywords: ["health", "doctor", "medicine", "pharmacy", "prescription", "hospital"]),
        .init(id: "fitness", name: "Fitness", symbol: "dumbbell", emoji: "💪", type: .todo, colorHex: "#FF6B6B",
              keywords: ["gym", "fitness", "workout", "training"]),
        .init(id: "work", name: "Work", symbol: "briefcase", emoji: "💼", type: .todo, colorHex: "#5856D6",
              keywords: ["work", "office", "project", "client"]),
        .init(id: "school", name: "School", symbol: "graduationcap", emoji: "🎓", type: .todo, colorHex: "#007AFF",
              keywords: ["school", "uni", "university", "study", "exam", "exams", "homework"]),
        .init(id: "reading", name: "Reading", symbol: "books.vertical", emoji: "📚", type: .general, colorHex: "#AF52DE",
              keywords: ["books", "reading", "to read"]),
        .init(id: "watch", name: "Watch list", symbol: "film", emoji: "🎬", type: .general, colorHex: "#636366",
              keywords: ["watch list", "watchlist", "movies", "films", "tv", "series", "netflix"]),
        .init(id: "car", name: "Car", symbol: "car", emoji: "🚗", type: .todo, colorHex: "#007AFF",
              keywords: ["car", "mot", "garage"]),
        .init(id: "money", name: "Money", symbol: "banknote", emoji: "💰", type: .general, colorHex: "#34C759",
              keywords: ["budget", "money", "bills", "savings", "finance"]),
        .init(id: "general", name: "General", symbol: "list.bullet.clipboard", emoji: "📝", type: .general, colorHex: "#636366",
              keywords: []),
    ]

    /// The kind a list's stored emoji stands for, if it is one.
    static func matching(emoji: String) -> ListKind? {
        byEmoji[ListIcon.normalized(emoji)]
    }

    /// The kind each list type starts as in the New List sheet.
    static func standard(for type: ListType) -> ListKind {
        let id = switch type {
        case .grocery: "groceries"
        case .todo: "todo"
        case .packing: "packing"
        case .gift: "gifts"
        case .general: "general"
        }
        return all.first { $0.id == id } ?? all[0]
    }

    /// The kind a list's name suggests ("Sam's wedding" → Wedding), longest
    /// matching phrase first so "dinner party" beats "party"; nil if none.
    static func suggested(forName name: String) -> ListKind? {
        let words = " " + String(name.lowercased().map { $0.isLetter || $0.isNumber ? $0 : " " }) + " "
        for (keyword, kind) in byKeyword where words.contains(" \(keyword) ") {
            return kind
        }
        return nil
    }

    private static let byEmoji: [String: ListKind] = Dictionary(
        all.map { (ListIcon.normalized($0.emoji), $0) }, uniquingKeysWith: { first, _ in first })

    private static let byKeyword: [(String, ListKind)] = all
        .flatMap { kind in kind.keywords.map { ($0.replacingOccurrences(of: "-", with: " "), kind) } }
        .sorted { $0.0.count > $1.0.count }
}

// MARK: - Icon

/// The icon a list shows on its tile: its kind's, else the SF Symbol for its
/// emoji where there's a clear match, else its type's. Lists keep their emoji;
/// only the drawing changes.
enum ListIcon {
    static func symbol(for emoji: String, type: ListType) -> String {
        if let kind = ListKind.matching(emoji: emoji) { return kind.symbol }
        return byEmoji[normalized(emoji)] ?? fallback(for: type)
    }

    static func fallback(for type: ListType) -> String {
        ListKind.standard(for: type).symbol
    }

    /// Emoji compared without variation selectors or joiners (❤️ = ❤).
    static func normalized(_ emoji: String) -> String {
        String(String.UnicodeScalarView(emoji.unicodeScalars.filter { $0.value != 0xFE0F && $0.value != 0x200D }))
    }

    /// Other emoji people chose for lists before kinds existed.
    static let byEmoji: [String: String] = Dictionary(uniqueKeysWithValues: legacy.map { (normalized($0.key), $0.value) })

    private static let legacy: [String: String] = [
        "🛒": "cart", "🛍": "bag", "🧺": "basket", "🥦": "carrot", "🥕": "carrot", "🍎": "carrot", "🥬": "carrot",
        "🧳": "suitcase", "💼": "briefcase", "🎒": "backpack", "✈": "airplane", "🏕": "tent", "⛺": "tent",
        "🏖": "beach.umbrella", "🌍": "globe.europe.africa", "🗺": "map", "🚗": "car", "🚲": "bicycle",
        "❤": "heart", "💕": "heart", "💖": "heart", "💗": "heart", "💘": "heart", "😍": "heart", "🥰": "heart",
        "💍": "heart", "🎁": "gift", "🎉": "party.popper", "🥳": "party.popper", "🎂": "birthday.cake",
        "🎄": "tree", "🎃": "sparkles", "⭐": "star", "🌟": "star", "✨": "sparkles",
        "✅": "checklist", "☑": "checklist", "📝": "list.bullet.clipboard", "📋": "list.bullet.clipboard",
        "🗒": "note.text", "📅": "calendar", "🗓": "calendar", "⏰": "alarm",
        "🏠": "house", "🏡": "house", "🛋": "sofa", "🛏": "bed.double", "🧹": "bubbles.and.sparkles",
        "🧼": "bubbles.and.sparkles", "🔧": "wrench.and.screwdriver", "🛠": "wrench.and.screwdriver",
        "🔨": "hammer", "💡": "lightbulb", "📦": "shippingbox",
        "🍽": "fork.knife", "🍕": "fork.knife", "🍔": "fork.knife", "🍝": "fork.knife", "🥘": "fork.knife",
        "🍷": "wineglass", "🍸": "wineglass", "🍺": "mug", "☕": "cup.and.saucer", "🍿": "popcorn",
        "🐶": "pawprint", "🐱": "pawprint", "🐾": "pawprint", "👶": "stroller", "🍼": "stroller", "🧸": "teddybear",
        "💊": "pills", "🏥": "cross.case", "🩺": "stethoscope", "💪": "dumbbell", "🏋": "dumbbell", "🏃": "figure.run",
        "📚": "books.vertical", "📖": "book", "🎓": "graduationcap", "✏": "pencil", "🎨": "paintpalette",
        "🎮": "gamecontroller", "🎵": "music.note", "🎶": "music.note", "🎬": "film", "🎭": "theatermasks",
        "🎟": "ticket", "📷": "camera", "💻": "laptopcomputer", "📱": "iphone", "✉": "envelope",
        "💰": "banknote", "💵": "banknote", "💳": "creditcard", "🏆": "trophy", "🚩": "flag",
        "🌱": "leaf", "🌿": "leaf", "🌸": "camera.macro", "☀": "sun.max", "❄": "snowflake", "🔥": "flame",
        "👕": "tshirt", "👗": "tshirt", "👟": "shoeprints.fill", "🧑‍🤝‍🧑": "person.2", "👨‍👩‍👧": "person.3",
    ]
}

// MARK: - Picker

/// The kinds as a two-row strip of icons to swipe through. `selection` is the
/// emoji of the chosen kind.
struct ListKindPicker: View {
    let selectedEmoji: String
    let tint: Color
    let onPick: (ListKind) -> Void

    var body: some View {
        let selected = ListKind.matching(emoji: selectedEmoji)
        ScrollViewReader { reader in
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHGrid(rows: [GridItem(.fixed(78), spacing: 8), GridItem(.fixed(78), spacing: 8)], spacing: 8) {
                ForEach(ListKind.all) { kind in
                    let isSelected = kind == selected
                    Button { onPick(kind) } label: {
                        VStack(spacing: 6) {
                            Image(systemName: kind.symbol)
                                .font(.app(size: 20, weight: .semibold))
                                .foregroundStyle(isSelected ? Theme.current.onListColor : tint)
                                .frame(width: 42, height: 42)
                                .background(isSelected ? tint : tint.opacity(0.12),
                                            in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                            // Grows with Dynamic Type up to the largest size the 78 pt row holds.
                            Text(kind.name)
                                .appFont(size: 11, weight: isSelected ? .semibold : .medium)
                                .foregroundStyle(isSelected ? .primary : .secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                                .dynamicTypeSize(...DynamicTypeSize.accessibility2)
                        }
                        .frame(width: 74)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(kind.name)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .accessibilityIdentifier("kind-\(kind.id)")
                    .id(kind.id)
                }
            }
            .padding(.horizontal, 2)
            .padding(.vertical, 4)
        }
        .animation(.easeInOut(duration: 0.15), value: selectedEmoji)
        // A kind chosen from the name (Wedding, far along) scrolls into view.
        .onChange(of: selected?.id, initial: true) { _, id in
            guard let id else { return }
            withAnimation(.easeInOut(duration: 0.25)) { reader.scrollTo(id, anchor: .center) }
        }
        }
    }
}

// MARK: - Icon & Colour sheet

/// An existing list's icon and colour (its type stays as it is).
struct ListLookSheet: View {
    let list: ClearList
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    var body: some View {
        let colors = Theme.current.listColors(list.accentColorHex)
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    HStack {
                        Spacer()
                        Image(systemName: ListIcon.symbol(for: list.emoji, type: list.listType))
                            .font(.app(size: 34, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 76, height: 76)
                            .background(colors.tile, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                            .accessibilityHidden(true)
                        Spacer()
                    }
                    VStack(alignment: .leading, spacing: 10) {
                        sectionLabel("Icon")
                        ListKindPicker(selectedEmoji: list.emoji, tint: colors.base) { kind in
                            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                            list.emoji = kind.emoji
                            list.markAsUpdated()
                        }
                    }
                    VStack(alignment: .leading, spacing: 10) {
                        sectionLabel("Colour")
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 12) {
                                ForEach(AppTheme.presetColors, id: \.hex) { item in
                                    swatch(item.hex, name: item.label)
                                }
                            }
                            .padding(.horizontal, 2)
                            // Room for each circle's 44 pt tap target inside the scroll view, which takes no taps past its edge.
                            .padding(.vertical, 5)
                        }
                    }
                }
                .padding(20)
            }
            .navigationTitle("Icon & Colour")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .barsStayPut()
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func sectionLabel(_ title: String) -> some View {
        Text(title)
            .appFont(size: 13, weight: .semibold)
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
    }

    private func swatch(_ hex: String, name: String) -> some View {
        let isSelected = list.accentColorHex.uppercased() == hex.uppercased()
        return Button {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            list.accentColorHex = hex
            list.markAsUpdated()
        } label: {
            Circle()
                .fill(Color(hex: hex))
                .frame(width: 34, height: 34)
                .overlay {
                    if isSelected {
                        Circle().strokeBorder(Color.primary.opacity(0.7), lineWidth: 2.5).padding(3)
                        Image(systemName: "checkmark").font(.app(size: 11, weight: .bold)).foregroundStyle(.white)
                    }
                }
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // The circles keep their 34 pt places 12 apart; each tap target reaches 5 pt past its circle.
        .padding(-5)
        .accessibilityLabel(name)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

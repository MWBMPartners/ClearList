//
//  ServicesItemIcons.swift
//  Clearlist
//
//  Which picture an item shows. The pictures and the words that lead to them are item-icons.txt, one a line:
//  `Name|what people call it|` and the drawing (`ItemIcon`). What they call it is ready to look up, as `words` leaves it;
//  one that ends in * is how a job begins, one in ? a beginning that says less than the thing does. Android reads the same file and matches the same way (`ItemIcons.kt`); both
//  check themselves against supabase/tests/item-icon-vectors.json.
//

import SwiftUI

// MARK: - Matching

/// The pictures by the words people write for them.
nonisolated struct ItemIconLibrary: Sendable {
    private struct Row { let name: String, drawing: String }

    private let rows: [Row]
    /// Rows by phrase, each word cut to its stem.
    private let phrases: [String: Int]
    /// Rows by what a job begins with: "Call Sam about the cake" is a phone.
    private let jobs: [String: Int]
    /// The same for beginnings that say less than the thing: "Order a cake" is a cake, "Order the usual" an order.
    private let openings: [String: Int]
    private let byName: [String: Int]
    /// The most words in a phrase.
    private let longest: Int

    /// The rest of a name after one of these describes the thing: "beans in tomato sauce", "card for Sam".
    private static let cuts: Set = ["in", "with", "for", "from", "without"]
    /// Words that usually say how a thing comes ("a bag of carrots"): they count only where nothing else does.
    private static let weak: Set = ["bag", "box", "pack", "packet", "tin", "can", "jar", "bottle", "tub", "tube", "carton", "roll", "piece",
                                    "slice", "set", "pair", "kit", "case", "bar", "block", "bunch", "stick", "cup", "glass", "bowl", "spray", "mix",
                                    "tray", "tower", "star", "king", "queen", "family", "child", "kid"]
    /// Left out of a job before it is looked up: "Buy some milk" is milk.
    private static let skipped: Set = ["a", "an", "the", "some", "of", "x", "buy", "get", "more", "new", "extra"]

    init(text: String) {
        var rows: [Row] = [], byName: [String: Int] = [:], phrases: [String: Int] = [:], jobs: [String: Int] = [:], openings: [String: Int] = [:], longest = 1
        for line in text.split(separator: "\n") {
            let fields = line.split(separator: "|", maxSplits: 2, omittingEmptySubsequences: false)
            guard fields.count == 3 else { continue }
            byName[String(fields[0])] = rows.count
            // A stand-in for a whole aisle has no phrases: it is never an item's own picture.
            for phrase in fields[1].split(separator: ",") {
                switch phrase.last {
                case "*": jobs[String(phrase.dropLast())] = rows.count
                case "?": openings[String(phrase.dropLast())] = rows.count
                default: phrases[String(phrase)] = rows.count
                }
                longest = max(longest, phrase.count { $0 == " " } + 1)
            }
            rows.append(Row(name: String(fields[0]), drawing: String(fields[2])))
        }
        (self.rows, self.phrases, self.jobs, self.openings, self.byName, self.longest) = (rows, phrases, jobs, openings, byName, longest)
    }

    /// The picture's name and drawing for an item called `name`: the longest phrase in it that has one, and of those
    /// the last ("chicken soup" is soup). `job`: on a list of things to do, how the name begins comes first ("Clean the
    /// oven", "Call Sam about the cake"), unless the whole of it is one thing.
    func match(_ name: String, job: Bool = false) -> (name: String, drawing: String)? {
        row(name, job).map { (rows[$0].name, rows[$0].drawing) }
    }

    func drawing(named name: String) -> String? { byName[name].map { rows[$0].drawing } }
    /// Where a name is in the file, and what the thing called exactly `phrase` (as `words` leaves it) is: for `ThingKinds`.
    func place(of name: String) -> Int? { byName[name] }
    func place(called phrase: String) -> Int? { phrases[phrase] }

    private func row(_ name: String, _ job: Bool) -> Int? {
        let all = Self.words(name)
        if job {
            let words = all.filter { !Self.skipped.contains($0) && !$0.contains(where: \.isNumber) }
            if let row = phrases[words.joined(separator: " ")] ?? beginning(of: words, in: jobs)?.row { return row }
            if let (row, rest) = beginning(of: words, in: openings) { return thing(in: rest) ?? row }
        }
        // "Tomatoes (cherry)", "Milk, semi skimmed" and "Cheese - mature" start with the thing.
        let head = Self.words(name.prefix(upTo: name.firstMatch(of: /[(,;]|\s[-–—]\s/)?.range.lowerBound ?? name.endIndex))
        return thing(in: head[...]) ?? find(all[...])
    }

    /// The longest beginning of a job that has a picture, and what follows it.
    private func beginning(of words: [String], in jobs: [String: Int]) -> (row: Int, rest: ArraySlice<String>)? {
        stride(from: min(longest, words.count), to: 0, by: -1).lazy
            .compactMap { count in jobs[words.prefix(count).joined(separator: " ")].map { ($0, words.dropFirst(count)) } }.first
    }

    private func thing(in words: ArraySlice<String>) -> Int? {
        let cut = words.indices.dropFirst().first { Self.cuts.contains(words[$0]) } ?? words.endIndex
        return find(words[..<cut]) ?? find(words)
    }

    private func find(_ words: ArraySlice<String>) -> Int? {
        var fallback: Int?
        for length in stride(from: min(longest, words.count), to: 0, by: -1) {
            for start in stride(from: words.endIndex - length, through: words.startIndex, by: -1) {
                guard let row = phrases[words[start..<start + length].joined(separator: " ")] else { continue }
                if length > 1 || !Self.weak.contains(words[start]) { return row }
                fallback = fallback ?? row
            }
        }
        return fallback
    }

    /// Lowercased, without accents or apostrophes, split at anything else, each word cut to its stem.
    static func words(_ text: some StringProtocol) -> [String] {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .filter { $0 != "'" && $0 != "’" }
            .split { !($0.isASCII && ($0.isLetter || $0.isNumber)) }
            .map { stem(String($0)) }
    }

    /// One form for a word and its plural ("tomatoes" and "tomato", "knives" and "knife"); not always a real word.
    private static func stem(_ word: String) -> String {
        for (end, stem) in [("ies", "y"), ("ie", "y"), ("oes", "o"), ("oe", "o"), ("ves", "f"), ("ve", "f"), ("fe", "f")]
        where word.count > end.count && word.hasSuffix(end) {
            return word.dropLast(end.count) + stem
        }
        guard word.count > 3, word.hasSuffix("s") else { return word }
        if ["sses", "shes", "ches", "xes", "zzes"].contains(where: word.hasSuffix) { return String(word.dropLast(2)) }
        return ["ss", "us", "is"].contains(where: word.hasSuffix) ? word : String(word.dropLast())
    }
}

// MARK: - What an item shows

/// Settings ▸ Appearance ▸ Pictures Next to Items. Off, no item shows a picture or an emoji, in the app or its widgets.
@MainActor @Observable
final class ItemPictureSetting {
    nonisolated static let key = "clearlist.itemPictures"
    static let shared = ItemPictureSetting()

    var isOn = UserDefaults.standard.object(forKey: key) as? Bool ?? true {
        didSet { UserDefaults.standard.set(isOn, forKey: Self.key) }
    }
}

/// An item's picture: the emoji someone chose for it, else the drawing for its name.
nonisolated enum ItemPicture: Equatable {
    case emoji(String), icon(ItemIcon)

    var emoji: String? { if case .emoji(let emoji) = self { emoji } else { nil } }
    var icon: ItemIcon? { if case .icon(let icon) = self { icon } else { nil } }
}

@MainActor
enum ItemIcons {
    /// Read once, off the main thread when `load` gets there first.
    nonisolated static let library = ItemIconLibrary(
        text: Bundle.main.url(forResource: "item-icons", withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "")

    nonisolated static func load() {
        Task.detached(priority: .utility) { _ = ThingKinds.library }
    }

    /// An item's drawing on a list of `type`: its name's, else its aisle's on a list of things to buy, pack or give, and a
    /// checklist on any other.
    static func icon(for name: String, aisle: AisleCategory, on type: ListType) -> ItemIcon? {
        let things = [.grocery, .packing, .gift].contains(type)
        let key = "\(things ? aisle.rawValue : "-")|\(name)"
        if let known = cache[key] { return known }
        let drawing = library.match(name, job: !things)?.drawing ?? library.drawing(named: things ? aisle.iconName : "To-Do List")
        let icon = drawing.flatMap(ItemIcon.init)
        cache[key] = icon
        return icon
    }

    private static var cache: [String: ItemIcon?] = [:]
}

extension ThingKinds {
    nonisolated static let library = ThingKinds(
        text: Bundle.main.url(forResource: "kinds", withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "",
        icons: ItemIcons.library)
}

extension ItemPicture {
    @MainActor static func shown(for item: ListItem) -> ItemPicture? {
        shown(item.name, emoji: item.emoji, aisle: item.category, on: item.list?.listType ?? .grocery)
    }

    /// For a name with no item behind it: a line of a receipt, something bought before. Pass `emoji` only where it came
    /// from an item: a receipt's lines carry their aisle's emoji, which nobody chose.
    @MainActor static func shown(_ name: String, emoji: String? = nil, aisle: AisleCategory = .other, on type: ListType = .grocery) -> ItemPicture? {
        guard ItemPictureSetting.shared.isOn else { return nil }
        let remembered = RememberedEmoji.shared.byName
        let emoji = emoji ?? remembered[EmojiMatchingService.key(for: name)] ?? ""
        if let emoji = ItemEmoji.shown(emoji, name: name, remembered: remembered) { return .emoji(emoji) }
        return ItemIcons.icon(for: name, aisle: aisle, on: type).map(ItemPicture.icon)
    }
}

private extension AisleCategory {
    /// The drawing that stands in for a thing in this aisle without one of its own.
    var iconName: String {
        switch self {
        case .produce: "Produce Aisle"
        case .meatSeafood: "Meat and Fish Aisle"
        case .dairy: "Dairy Aisle"
        case .bakery: "Bakery Aisle"
        case .cannedPantry: "Pantry Aisle"
        case .frozen: "Frozen Aisle"
        case .beverages: "Drinks Aisle"
        case .snacks: "Snacks Aisle"
        case .spicesCondiments: "Spices Aisle"
        case .household: "Household Aisle"
        case .cleaning: "Cleaning Aisle"
        case .healthPharmacy: "Pharmacy Aisle"
        case .other: "Anything"
        }
    }
}

// MARK: - View

/// An item's picture, `size` points across and growing with Dynamic Type.
struct ItemPictureView: View {
    let picture: ItemPicture
    @ScaledMetric private var size: CGFloat

    init(_ picture: ItemPicture, size: CGFloat, relativeTo style: Font.TextStyle = .title3) {
        self.picture = picture
        _size = ScaledMetric(wrappedValue: size, relativeTo: style)
    }

    var body: some View {
        switch picture {
        case .icon(let icon): ItemIconView(icon: icon, ink: Theme.current.text, size: size)
        // An emoji's glyph is wider than its point size; the names beside both start at the same place.
        case .emoji(let emoji): Text(emoji).font(.app(size: size * 0.8)).frame(minWidth: size).accessibilityHidden(true)
        }
    }
}

/// The picture beside a name with no item behind it; nothing with the pictures off.
struct NamedItemPicture: View {
    let name: String
    var emoji: String?
    var aisle = AisleCategory.other, type = ListType.grocery
    let size: CGFloat

    var body: some View {
        if let picture = ItemPicture.shown(name, emoji: emoji, aisle: aisle, on: type) { ItemPictureView(picture, size: size) }
    }
}

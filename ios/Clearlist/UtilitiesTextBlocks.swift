//
//  UtilitiesTextBlocks.swift
//  Clearlist
//
//  The text read from a picture, in the order a person reads it (V2). A recogniser gives loose lines with their places; sorted
//  by height alone, two cards side by side come out mixed line by line. Here the lines that stand together make a block, a
//  table keeps its rows, and the blocks follow each other with a blank line between. It goes by where the text stands and
//  whether it is a number, never by what it says. Pure, and the same on Android (`TextBlocks.kt`): both run
//  TextBlocksVectors.json.
//

import Foundation

/// One line a recogniser found, and its corners in pixels from the picture's top left, y down: the text's own top left, top
/// right, bottom right and bottom left, so a turned page is read as it was written.
nonisolated struct TextPiece: Sendable, Equatable {
    var text: String
    var corners: [Double]
}

nonisolated enum TextBlocks {
    static func text(_ pieces: [TextPiece]) -> String {
        blocks(pieces).map { $0.joined(separator: "\n") }.joined(separator: "\n\n")
    }

    /// The blocks in reading order, each its lines; what stands on one line of a block is joined with two spaces.
    static func blocks(_ pieces: [TextPiece]) -> [[String]] {
        let runs = runs(of: upright(pieces))
        guard !runs.isEmpty else { return [] }
        let blocks = tables(stacks(runs).map(Block.init))
        return ordered(blocks).map { $0.rows.map { $0.map(\.text).joined(separator: "  ") } }
    }

    // MARK: Shapes

    /// An upright box, y down. On a right-to-left page x runs from the right, so "left" always means "read first".
    struct Box {
        var text = ""
        var left, top, right, bottom: Double
        var height: Double { bottom - top }
        var width: Double { right - left }
        var middle: Double { (top + bottom) / 2 }

        func over(_ o: Box) -> Double { min(right, o.right) - max(left, o.left) }
        func beside(_ o: Box) -> Bool { min(bottom, o.bottom) - max(top, o.top) > 0 }
        func union(_ o: Box) -> Box {
            Box(left: min(left, o.left), top: min(top, o.top), right: max(right, o.right), bottom: max(bottom, o.bottom))
        }
    }

    /// What a column holds: numbers, words, words with numbers, or not one sort of thing.
    enum Sort { case values, words, coded, varied }

    struct Block {
        var rows: [[Box]]
        var box: Box

        init(_ boxes: [Box]) {
            var rows: [[Box]] = []
            for b in boxes.sorted(by: { ($0.middle, $0.left) < ($1.middle, $1.left) }) {
                if let first = rows.last?.first, abs(b.middle - first.middle) <= 0.5 * min(b.height, first.height) {
                    rows[rows.count - 1].append(b)
                } else {
                    rows.append([b])
                }
            }
            self.rows = rows.map { $0.sorted { ($0.left, $0.middle) < ($1.left, $1.middle) } }
            box = boxes.dropFirst().reduce(boxes[0]) { $0.union($1) }
        }

        /// The first row of three or more may be a heading.
        var sort: Sort {
            let all = rows.map { TextBlocks.sort($0.map(\.text).joined(separator: " ")) }
            let own = all.count >= 3 ? Array(all.dropFirst()) : all
            return [Sort.values, .words, .coded].first { s in own.filter { $0 == s }.count * 5 >= own.count * 4 } ?? .varied
        }
        /// The first row is set in another size than the rest: a title over its card, a small heading over its value.
        var isHeaded: Bool {
            let sizes = rows.map { $0[0].height }, rest = sizes.dropFirst().sorted()
            guard !rest.isEmpty else { return false }
            let usual = rest[rest.count / 2]
            return max(sizes[0], usual) > 1.3 * min(sizes[0], usual)
        }
        /// Lines too long to be labels: running text.
        var isProse: Bool { rows.map { $0.reduce(0) { $0 + $1.text.unicodeScalars.count } }.sorted()[rows.count / 2] > 24 }

        /// How many tenths of these rows have one of `o`'s on the same line, give or take `slack` of a line.
        func shared(with o: Block, slack: Double = 0.35) -> Int {
            rows.filter { r in o.rows.contains { abs($0[0].middle - r[0].middle) <= slack * min($0[0].height, r[0].height) } }.count * 10 / rows.count
        }
    }

    /// A value is mostly its number: "1.45", "2 x", "10:30", "350,00 kr".
    static func sort(_ text: String) -> Sort {
        guard text.unicodeScalars.contains(where: { $0.properties.generalCategory == .decimalNumber }) else { return .words }
        var run = 0, longest = 0, letters = 0
        for u in text.unicodeScalars {
            if u.properties.isAlphabetic { run += 1; letters += 1; longest = max(longest, run) } else { run = 0 }
        }
        return longest <= 3 && letters <= 4 ? .values : .coded
    }

    // MARK: Steps

    /// The boxes with the page's turn taken out: first the way most of the text runs, then what is left of it in the long lines
    /// (a recogniser often gives a short piece of a tilted line a level box), which changes down a page seen at an angle.
    static func upright(_ pieces: [TextPiece]) -> [Box] {
        let given = pieces.compactMap { p -> TextPiece? in
            let text = p.text.replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces)
            return text.isEmpty || p.corners.count != 8 ? nil : TextPiece(text: text, corners: p.corners)
        }
        let dx = given.reduce(0) { $0 + $1.corners[2] - $1.corners[0] }, dy = given.reduce(0) { $0 + $1.corners[3] - $1.corners[1] }
        let length = (dx * dx + dy * dy).squareRoot()
        let cos = length > 0 ? dx / length : 1, sin = length > 0 ? dy / length : 0
        var boxes: [Box] = [], long: [(at: Double, slope: Double)] = []
        for p in given {
            let c = p.corners
            func side(_ a: Int, _ b: Int) -> Double {
                let x = c[b] - c[a], y = c[b + 1] - c[a + 1]
                return (x * x + y * y).squareRoot()
            }
            let x = (c[0] + c[2] + c[4] + c[6]) / 4, y = (c[1] + c[3] + c[5] + c[7]) / 4
            let across = x * cos + y * sin, down = y * cos - x * sin
            let width = (side(0, 2) + side(6, 4)) / 2, height = (side(0, 6) + side(2, 4)) / 2
            boxes.append(Box(text: p.text, left: across - width / 2, top: down - height / 2, right: across + width / 2, bottom: down + height / 2))
            let run = (c[2] - c[0]) * cos + (c[3] - c[1]) * sin
            if run > 0, width >= 5 * height { long.append((down, ((c[3] - c[1]) * cos - (c[2] - c[0]) * sin) / run)) }
        }
        let lean = lean(long)
        let centre = ((boxes.map(\.left).min() ?? 0) + (boxes.map(\.right).max() ?? 0)) / 2
        let rightToLeft = given.reduce(0) { $0 + leaning($1.text) } < 0
        return boxes.map { b in
            let shift = (lean.at + lean.change * b.middle) * ((b.left + b.right) / 2 - centre)
            return Box(text: b.text, left: rightToLeft ? -b.right : b.left, top: b.top - shift, right: rightToLeft ? -b.left : b.right, bottom: b.bottom - shift)
        }
    }

    /// The slope of the lines and how it changes down the page: the middle one of what every two of them say.
    private static func lean(_ long: [(at: Double, slope: Double)]) -> (at: Double, change: Double) {
        guard !long.isEmpty else { return (0, 0) }
        func middle(_ v: [Double]) -> Double { v.sorted()[v.count / 2] }
        var changes: [Double] = []
        if long.count >= 4 {
            for i in long.indices {
                for j in long.indices where i < j && long[i].at != long[j].at { changes.append((long[j].slope - long[i].slope) / (long[j].at - long[i].at)) }
            }
        }
        let change = changes.isEmpty ? 0 : middle(changes)
        return (middle(long.map { $0.slope - change * $0.at }), change)
    }

    /// Letters written left to right, less those written right to left (Hebrew, Arabic and their neighbours).
    private static func leaning(_ text: String) -> Int {
        text.unicodeScalars.reduce(0) { sum, u in
            guard u.properties.isAlphabetic else { return sum }
            return sum + ((0x0590...0x08FF).contains(u.value) || (0xFB1D...0xFDFF).contains(u.value) || (0xFE70...0xFEFF).contains(u.value) ? -1 : 1)
        }
    }

    /// Pieces a word space apart on one line are one run.
    private static func runs(of boxes: [Box]) -> [[Box]] {
        groups(boxes) { a, b in
            let h = min(a.height, b.height)
            return abs(a.middle - b.middle) <= 0.5 * h && -a.over(b) <= h
        }
    }

    /// Runs that stand under each other: each is the only one below the other. A heading over two columns belongs to neither.
    private static func stacks(_ runs: [[Box]]) -> [[Box]] {
        let boxes = runs.map { $0.dropFirst().reduce($0[0]) { $0.union($1) } }
        func covers(_ a: Box, _ b: Box) -> Bool { a.over(b) >= 0.3 * min(a.width, b.width) }
        func line(_ a: Int, _ b: Int) -> Double { (boxes[a].height + boxes[b].height) / 2 }
        func gap(_ a: Int, _ b: Int) -> Double { boxes[b].top - boxes[a].bottom }
        let below = boxes.indices.map { a in
            let under = boxes.indices.filter { $0 != a && boxes[$0].middle > boxes[a].middle && gap(a, $0) <= 3 * line(a, $0) && !lined(boxes[$0], boxes[a]) && covers(boxes[a], boxes[$0]) }
            return under.filter { b in !under.contains { $0 != b && boxes[$0].middle < boxes[b].middle && !lined(boxes[$0], boxes[b]) && covers(boxes[$0], boxes[b]) } }
        }
        var above = Array(repeating: 0, count: boxes.count)
        for b in below.joined() { above[b] += 1 }
        let pairs = boxes.indices.flatMap { a in below[a].count == 1 && above[below[a][0]] == 1 ? [(a, below[a][0])] : [] }
        let gaps = pairs.map { gap($0.0, $0.1) }.sorted()
        // A page set wide apart all over is still one block.
        let usual = gaps.isEmpty ? 0 : gaps[gaps.count / 2]
        var group = Array(boxes.indices)
        for (a, b) in pairs {
            guard gap(a, b) <= max(1.4 * line(a, b), 1.25 * usual) else { continue }
            let from = group[b], to = group[a]
            for i in group.indices where group[i] == from { group[i] = to }
        }
        return boxes.indices.filter { !group[..<$0].contains(group[$0]) }.map { i in
            boxes.indices.filter { group[$0] == group[i] }.flatMap { runs[$0] }
        }
    }

    /// Two that stand on one line.
    private static func lined(_ a: Box, _ b: Box) -> Bool { abs(a.middle - b.middle) <= 0.5 * min(a.height, b.height) }

    /// Columns whose rows go together become one block: an item and its price, a label and its value. Columns that each hold a
    /// bit of everything are things of their own.
    private static func tables(_ blocks: [Block]) -> [Block] {
        let sorts = blocks.map(\.sort)
        var pairs: [(Int, Int)] = []
        for l in blocks.indices {
            for r in blocks.indices where l != r {
                let a = blocks[l].box, b = blocks[r].box
                guard a.beside(b), a.left < b.left, a.over(b) <= 0.1 * min(a.width, b.width) else { continue }
                let between = blocks.indices.contains { k in
                    let c = blocks[k].box
                    return k != l && k != r && c.beside(a) && c.beside(b) && c.left > a.left && c.right < b.right && c.over(a) <= 0.1 * min(c.width, a.width) && c.over(b) <= 0.1 * min(c.width, b.width)
                }
                if !between { pairs.append((l, r)) }
            }
        }
        var group = Array(blocks.indices), priced = Set<Int>()
        func join(_ l: Int, _ r: Int) {
            let from = group[r], to = group[l]
            for i in group.indices where group[i] == from { group[i] = to }
        }
        // Numbers belong to what is read before them.
        for (l, r) in pairs where sorts[r] == .values && goes(blocks[l], blocks[r]) { join(l, r); priced.insert(r) }
        for (l, r) in pairs where sorts[r] != .values && goes(blocks[l], blocks[r], priced: priced.contains(l)) { join(l, r) }
        return blocks.indices.filter { !group[..<$0].contains(group[$0]) }.map { i in
            Block(blocks.indices.filter { group[$0] == group[i] }.flatMap { blocks[$0].rows.joined() })
        }
    }

    /// Whether two columns are read row by row. `priced`: the left one is numbers that already belong to what is before them.
    private static func goes(_ l: Block, _ r: Block, priced: Bool = false) -> Bool {
        let there = l.shared(with: r), back = r.shared(with: l)
        let labels = l.rows.count > 1 && !l.isHeaded && !(l.isProse && r.isProse)
        return switch (l.sort, r.sort) {
        case (_, .values): r.shared(with: l, slack: 0.5) >= 6
        case (.values, _): there >= 6 && !priced || there >= 9 && back >= 9
        case (.varied, .varied): false
        case (.words, _): labels && there >= 8 && back >= 5
        default: labels && there >= 9 && back >= 9
        }
    }

    /// Top to bottom; where blocks stand side by side for a while, one column after the other.
    private static func ordered(_ blocks: [Block]) -> [Block] {
        guard blocks.count > 1 else { return blocks }
        let sorted = blocks.sorted { ($0.box.top, $0.box.left) < ($1.box.top, $1.box.left) }
        var bands: [[Block]] = []
        var bottom = -Double.infinity
        for b in sorted {
            if b.box.top >= bottom || bands.isEmpty { bands.append([b]) } else { bands[bands.count - 1].append(b) }
            bottom = max(bottom, b.box.bottom)
        }
        var out: [Block] = [], at = 0
        while at < bands.count {
            guard bands[at].count > 1 else { out += bands[at]; at += 1; continue }
            var done = false
            for end in stride(from: bands.count, to: at, by: -1) where bands[end - 1].count > 1 {
                guard let columns = columns(Array(bands[at..<end].joined())) else { continue }
                out += columns.flatMap(ordered)
                at = end
                done = true
                break
            }
            if !done { out += bands[at]; at += 1 }
        }
        return out
    }

    /// The two sides of the widest gap that runs all the way down, if they do stand side by side: the two sides of a chat
    /// don't. Sides that are read row by row are one block after all.
    private static func columns(_ blocks: [Block]) -> [[Block]]? {
        let sorted = blocks.sorted { ($0.box.left, $0.box.top) < ($1.box.left, $1.box.top) }
        func facing(_ a: ArraySlice<Block>, _ b: ArraySlice<Block>) -> Bool { a.filter { x in b.contains { $0.box.beside(x.box) } }.count * 2 >= a.count }
        var right = sorted[0].box.right, widest = 0.0, at: Int?
        for i in 1..<sorted.count {
            let gap = sorted[i].box.left - right
            if gap > widest, facing(sorted[..<i], sorted[i...]), facing(sorted[i...], sorted[..<i]) { widest = gap; at = i }
            right = max(right, sorted[i].box.right)
        }
        guard let at else { return nil }
        let sides = [Array(sorted[..<at]), Array(sorted[at...])]
        let whole = sides.map { Block($0.flatMap { $0.rows.joined() }) }
        return goes(whole[0], whole[1]) ? [[Block((sides[0] + sides[1]).flatMap { $0.rows.joined() })]] : sides
    }

    /// The boxes that hang together by `linked`, each group in the order given.
    private static func groups(_ boxes: [Box], linked: (Box, Box) -> Bool) -> [[Box]] {
        var group = Array(boxes.indices)
        for a in boxes.indices {
            for b in boxes.indices where a < b && group[a] != group[b] && linked(boxes[a], boxes[b]) {
                let from = group[b], to = group[a]
                for i in group.indices where group[i] == from { group[i] = to }
            }
        }
        return boxes.indices.filter { !group[..<$0].contains(group[$0]) }.map { i in boxes.indices.filter { group[$0] == group[i] }.map { boxes[$0] } }
    }
}

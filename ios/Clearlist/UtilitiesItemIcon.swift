//
//  UtilitiesItemIcon.swift
//  Clearlist
//
//  The picture of a thing people buy, pack or give: an outline in the text's colour, the same in every style. Compiled
//  into the app and the widget extension; Android draws the same lines (`ItemIcon.kt`).
//

import SwiftUI

/// One drawing on a 48 × 48 square: `body|solid part|lines on it|lines around it`, each an SVG path (the last four
/// fields of a line in item-icons.txt).
nonisolated struct ItemIcon: Equatable, Sendable {
    /// The text it was read from, for handing it to a widget.
    let drawing: String
    private let body, part, inner, outer: Path

    init?(drawing: String) {
        let paths = drawing.split(separator: "|", omittingEmptySubsequences: false).map { Path(svg: $0) }
        guard paths.count == 4, let body = paths[0], let part = paths[1], let inner = paths[2], let outer = paths[3] else { return nil }
        self.drawing = drawing
        (self.body, self.part, self.inner, self.outer) = (body, part, inner, outer)
    }

    static func == (a: ItemIcon, b: ItemIcon) -> Bool { a.drawing == b.drawing }

    /// Draws it on a 48 × 48 canvas. The body hides what is behind it but lets the page show through, and a line that
    /// crosses the solid part is cut out of it.
    func draw(in canvas: GraphicsContext, ink: Color) {
        let outline = StrokeStyle(lineWidth: 1.9, miterLimit: 4)
        let detail = StrokeStyle(lineWidth: 2.2, lineCap: .round, lineJoin: .round)
        canvas.drawLayer { layer in
            var eraser = layer
            eraser.blendMode = .destinationOut
            layer.stroke(outer, with: .color(ink), style: detail)
            eraser.fill(body, with: .color(.black))
            layer.stroke(body, with: .color(ink), style: outline)
            layer.fill(part, with: .color(ink))
            layer.stroke(part, with: .color(ink), style: outline)
            layer.stroke(inner, with: .color(ink), style: detail)
            eraser.clip(to: part)
            eraser.stroke(inner, with: .color(.black), style: detail)
        }
    }
}

/// An item's picture at `size`; the item's name beside it says what it is.
struct ItemIconView: View {
    let icon: ItemIcon
    let ink: Color
    let size: CGFloat

    var body: some View {
        Canvas { context, canvas in
            context.scaleBy(x: canvas.width / 48, y: canvas.height / 48)
            icon.draw(in: context, ink: ink)
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

// MARK: - SVG paths

extension Path {
    /// The path an SVG `d` describes (every command, in either case; no exponents); nil if it can't be read.
    nonisolated init?(svg: some StringProtocol) {
        self.init()
        var numbers: [Double] = [], number = "", command: Character?
        var now = CGPoint.zero, start = CGPoint.zero
        // The last control point, for S and T.
        var cubic: CGPoint?, quad: CGPoint?

        func point(_ index: Int, _ relative: Bool) -> CGPoint {
            CGPoint(x: numbers[index] + (relative ? now.x : 0), y: numbers[index + 1] + (relative ? now.y : 0))
        }
        func mirrored(_ control: CGPoint?) -> CGPoint {
            control.map { CGPoint(x: 2 * now.x - $0.x, y: 2 * now.y - $0.y) } ?? now
        }
        /// Runs `command` if its numbers are all there. A pair after M or m is a line.
        func run() {
            guard let letter = command, let count = Self.svgNumbers[Character(letter.uppercased())], numbers.count == count else { return }
            let relative = letter.isLowercase
            var nextCubic: CGPoint?, nextQuad: CGPoint?
            switch letter.uppercased() {
            case "M":
                now = point(0, relative); start = now
                move(to: now)
                command = relative ? "l" : "L"
            case "L": now = point(0, relative); addLine(to: now)
            case "H": now.x = numbers[0] + (relative ? now.x : 0); addLine(to: now)
            case "V": now.y = numbers[0] + (relative ? now.y : 0); addLine(to: now)
            case "C", "S":
                let short = count == 4
                let first = short ? mirrored(cubic) : point(0, relative)
                let last = point(short ? 0 : 2, relative)
                now = point(count - 2, relative)
                addCurve(to: now, control1: first, control2: last)
                nextCubic = last
            case "Q", "T":
                let control = count == 2 ? mirrored(quad) : point(0, relative)
                now = point(count - 2, relative)
                addQuadCurve(to: now, control: control)
                nextQuad = control
            case "A":
                let end = point(5, relative)
                addSVGArc(from: now, to: end, radii: CGSize(width: numbers[0], height: numbers[1]), degrees: numbers[2],
                          large: numbers[3] != 0, clockwise: numbers[4] != 0)
                now = end
            default: break
            }
            (cubic, quad) = (nextCubic, nextQuad)
            numbers = []
        }
        /// Ends the number being read; false if it isn't one or no command takes it.
        func flush() -> Bool {
            guard !number.isEmpty else { return true }
            guard let value = Double(number), command != nil else { return false }
            numbers.append(value)
            number = ""
            run()
            return true
        }
        for character in svg {
            switch character {
            case "0"..."9": number.append(character)
            case ".":
                if number.contains("."), !flush() { return nil }
                number.append(character)
            case "-":
                guard flush() else { return nil }
                number.append(character)
            case " ", ",": guard flush() else { return nil }
            default:
                guard flush(), numbers.isEmpty else { return nil }
                if character == "Z" || character == "z" {
                    closeSubpath()
                    now = start
                    (command, cubic, quad) = (nil, nil, nil)
                } else {
                    guard Self.svgNumbers[Character(character.uppercased())] != nil else { return nil }
                    command = character
                }
            }
        }
        guard flush(), numbers.isEmpty else { return nil }
    }

    /// How many numbers each command takes.
    private nonisolated static let svgNumbers: [Character: Int] = ["M": 2, "L": 2, "H": 1, "V": 1, "C": 6, "S": 4, "Q": 4, "T": 2, "A": 7]

    /// An SVG elliptical arc as cubic curves (SVG 1.1, appendix F.6: end points to centre), a quarter turn at most each.
    private nonisolated mutating func addSVGArc(from a: CGPoint, to b: CGPoint, radii: CGSize, degrees: Double, large: Bool, clockwise: Bool) {
        var rx = abs(radii.width), ry = abs(radii.height)
        guard a != b else { return }
        guard rx > 0, ry > 0 else { addLine(to: b); return }
        let turn = degrees * .pi / 180, cosine = cos(turn), sine = sin(turn)
        let halfX = (a.x - b.x) / 2, halfY = (a.y - b.y) / 2
        let x = cosine * halfX + sine * halfY, y = cosine * halfY - sine * halfX
        let stretch = x * x / (rx * rx) + y * y / (ry * ry)
        if stretch > 1 { rx *= stretch.squareRoot(); ry *= stretch.squareRoot() }
        let below = rx * rx * y * y + ry * ry * x * x
        let factor = (max(0, rx * rx * ry * ry - below) / below).squareRoot() * (large == clockwise ? -1 : 1)
        let cx = factor * rx * y / ry, cy = -factor * ry * x / rx
        let from = atan2((y - cy) / ry, (x - cx) / rx)
        var sweep = atan2((-y - cy) / ry, (-x - cx) / rx) - from
        if clockwise, sweep < 0 { sweep += 2 * .pi }
        if !clockwise, sweep > 0 { sweep -= 2 * .pi }
        let place = CGAffineTransform(a: cosine, b: sine, c: -sine, d: cosine,
                                      tx: cosine * cx - sine * cy + (a.x + b.x) / 2, ty: sine * cx + cosine * cy + (a.y + b.y) / 2)
        let pieces = max(1, Int((abs(sweep) / (.pi / 2) - 1e-6).rounded(.up)))
        let step = sweep / Double(pieces), reach = 4 / 3 * tan(step / 4)
        for piece in 0..<pieces {
            let t = from + Double(piece) * step, u = t + step
            func on(_ angle: Double, _ along: Double) -> CGPoint {
                CGPoint(x: rx * (cos(angle) - along * sin(angle)), y: ry * (sin(angle) + along * cos(angle))).applying(place)
            }
            addCurve(to: piece == pieces - 1 ? b : on(u, 0), control1: on(t, reach), control2: on(u, -reach))
        }
    }
}

//
//  ViewsFlipClock.swift
//  Clearlist
//
//  The split-flap countdown: days, hours, minutes and seconds on digit cards that
//  flip about their middle. Used on a list's event card; trips show it counting
//  down to departure. `FlipClockView` needs only a date, an accent and a style.
//  The units, digits and motion rules live in UtilitiesFlipClock.swift.
//

import SwiftUI

/// A flip clock counting down to `date`. Ticks with `CountdownSchedule` (each second
/// in the final day, each minute otherwise),
/// plays the celebration at zero, and reads aloud as "Countdown: 5 hours, 12 minutes, 3 seconds".
struct FlipClockView: View {
    let date: Date
    /// The list's colour; the digits use its darker "ink" shade for the style, which
    /// keeps light colours such as Amber at 3:1 or better against the card.
    let accentHex: String
    var style: AppStyle = StyleStore.shared.style

    private var accent: Color { FlipClockInk.digit(accentHex, style: style) }

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isLuminanceReduced) private var luminanceReduced
    @State private var showConfetti = false

    var body: some View {
        if typeSize.isAccessibilitySize {
            // The cards won't fit at the largest sizes: the compact pill reads the same.
            CountdownPill(date: date, accentColor: accent)
                .accessibilityIdentifier("event-countdown")
        } else {
            clock
        }
    }

    private var clock: some View {
        TimelineView(CountdownSchedule(date: date)) { context in
            let phase = EventPhase(date: date, now: context.date)
            // Seconds except on the always-on display (`context.cadence` says nothing useful).
            let showsSeconds = !luminanceReduced
            let face = FlipClockFace(to: date, now: context.date, showsSeconds: showsSeconds)
            let secondsLeft = date.timeIntervalSince(context.date)
            Group {
                if phase != .over {
                    if let face {
                        // Too wide for the row (1000 days at the largest sizes on a small phone): the pill.
                        ViewThatFits(in: .horizontal) {
                            FlipClockFaceView(face: face, accent: accent, theme: Theme.theme(for: style),
                                              motion: .resolve(reduceMotion: reduceMotion),
                                              pulsing: FlipClockMotion.pulses(secondsLeft: secondsLeft, reduceMotion: reduceMotion))
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel("Countdown: \(face.spokenText)")
                                .accessibilityAddTraits(.updatesFrequently)
                            CountdownPill(date: date, accentColor: accent)
                        }
                    } else {
                        timeReached
                    }
                }
            }
            .accessibilityIdentifier("event-countdown")
            .overlay { if showConfetti { ConfettiView(color: accent) } }
            .onChange(of: phase) { old, new in
                if old == .upcoming && new == .celebrating { celebrate() }
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    private var timeReached: some View {
        HStack(spacing: 5) {
            Image(systemName: "party.popper.fill").font(.app(size: 12, weight: .semibold))
            Text("It's time!").font(.appNumber(size: 14, weight: .semibold))
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Event time reached")
        .foregroundStyle(accent)
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .glassPill(accent: accent, selected: true)
    }

    private func celebrate() {
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        showConfetti = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { showConfetti = false }
    }
}

/// The cards for one face, grouped by unit with captions beneath.
private struct FlipClockFaceView: View {
    let face: FlipClockFace
    let accent: Color
    let theme: Theme
    let motion: FlipClockMotion
    let pulsing: Bool

    @ScaledMetric(relativeTo: .title) private var fontSize: CGFloat = 30
    @ScaledMetric(relativeTo: .caption2) private var captionSize: CGFloat = 11
    @ScaledMetric(relativeTo: .title) private var dotSize: CGFloat = 3

    private var cardSize: CGSize { CGSize(width: fontSize * 0.84, height: fontSize * 1.18) }

    var body: some View {
        HStack(alignment: .top, spacing: 4) {
            ForEach(Array(face.groups.enumerated()), id: \.element.unit) { index, group in
                if index > 0 { colon }
                VStack(spacing: 4) {
                    HStack(spacing: 3) {
                        // Keyed by "unit.place", so only a digit that changed is the same card.
                        ForEach(group.cards) { card in
                            FlipDigitCard(digit: card.digit, accent: accent, theme: theme, motion: motion,
                                          size: cardSize, fontSize: fontSize)
                        }
                    }
                    Text(group.unit.label)
                        .font(.app(size: captionSize, weight: .medium))
                        .textCase(theme.capitalHeaders ? .uppercase : nil)
                        .foregroundStyle(theme.textSecondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                }
                .keyframeAnimator(initialValue: 1.0, trigger: pulsing && group.unit == .seconds ? face.text : "") { content, scale in
                    content.scaleEffect(scale)
                } keyframes: { _ in
                    // Swell and settle once per second through the final 10 s.
                    CubicKeyframe(FlipClockMotion.pulseScale, duration: 0.12)
                    CubicKeyframe(1, duration: 0.3)
                }
            }
        }
        // Digits read left to right in every language.
        .environment(\.layoutDirection, .leftToRight)
    }

    private var colon: some View {
        VStack(spacing: fontSize * 0.2) {
            Circle().frame(width: dotSize, height: dotSize)
            Circle().frame(width: dotSize, height: dotSize)
        }
        .foregroundStyle(theme.textTertiary)
        .frame(height: cardSize.height)
    }
}

/// One digit. Flips about its middle: the old digit's top half falls over the hinge
/// (0 to 90 degrees), then the new digit's bottom half lands (90 to 0), all one
/// 0.35 s ease-in. With Reduce Motion the digits cross-fade instead.
private struct FlipDigitCard: View {
    let digit: Int
    let accent: Color
    let theme: Theme
    let motion: FlipClockMotion
    let size: CGSize
    let fontSize: CGFloat

    @State private var current: Int
    @State private var previous: Int
    @State private var progress: Double = 1

    init(digit: Int, accent: Color, theme: Theme, motion: FlipClockMotion, size: CGSize, fontSize: CGFloat) {
        self.digit = digit
        self.accent = accent
        self.theme = theme
        self.motion = motion
        self.size = size
        self.fontSize = fontSize
        _current = State(initialValue: digit)
        _previous = State(initialValue: digit)
    }

    var body: some View {
        ZStack {
            switch motion {
            case .crossFade:
                face(digit).id(digit).transition(.opacity)
            case .flip:
                half(current, top: true)
                    .frame(maxHeight: .infinity, alignment: .top)
                half(progress >= 1 ? current : previous, top: false)
                    .frame(maxHeight: .infinity, alignment: .bottom)
                if progress < 1 {
                    FlipFlap(progress: progress, previous: previous, current: current) { AnyView(half($0, top: $1)) }
                }
                hinge
            }
        }
        .frame(width: size.width, height: size.height)
        .animation(motion == .crossFade ? .easeInOut(duration: FlipClockMotion.crossFadeDuration) : nil, value: digit)
        .onChange(of: digit) { old, new in
            guard motion == .flip else { return }
            previous = old
            current = new
            progress = 0
            withAnimation(.easeIn(duration: FlipClockMotion.flipDuration)) { progress = 1 }
        }
    }

    private var hinge: some View {
        Rectangle().fill(theme.separator).frame(height: 1)
    }

    private var shape: RoundedRectangle {
        RoundedRectangle(cornerRadius: min(theme.chipRadius, 8), style: .continuous)
    }

    /// The whole card with `digit` on it.
    private func face(_ digit: Int) -> some View {
        ZStack {
            shape.fill(theme.surface)
            if theme.style == .ledger { shape.strokeBorder(theme.separator, lineWidth: 1) }
            Text("\(digit)")
                .font(.appNumber(size: fontSize, weight: .semibold))
                .foregroundStyle(accent)
        }
        .frame(width: size.width, height: size.height)
    }

    /// The top or bottom half of the card with `digit`.
    private func half(_ digit: Int, top: Bool) -> some View {
        face(digit)
            .overlay(Color.black.opacity(top ? 0 : FlipClockInk.bottomShade).clipShape(shape))
            .frame(height: size.height / 2, alignment: top ? .top : .bottom)
            .clipped()
    }
}

/// The digits' colour: the list's ink, darkened (or lifted) until it reaches 3:1 against the card and against
/// its bottom half, which lays 7% black over it (`half`), in light and in dark.
enum FlipClockInk {
    /// The share of black over the bottom half.
    static let bottomShade = 0.07

    private static let cache = LookupCache<Color>()

    static func digit(_ hex: String, style: AppStyle) -> Color {
        let theme = Theme.theme(for: style)
        let ink = theme.listColors(hex).ink
        #if canImport(UIKit) && !os(watchOS)
        return cache.value(for: "\(style.rawValue)|\(hex)") {
            func fixed(_ dark: Bool) -> String {
                let surface = resolvedHex(theme.surface, dark)
                return AccentContrast.readable(resolvedHex(ink, dark),
                                               onAll: [surface, AccentContrast.darkened(surface, by: bottomShade)],
                                               minimum: 3)
            }
            return Color(light: fixed(false), dark: fixed(true))
        }
        #else
        return ink
        #endif
    }

    #if canImport(UIKit) && !os(watchOS)
    /// `color` as sRGB hex in the light or dark appearance.
    static func resolvedHex(_ color: Color, _ dark: Bool) -> String {
        let ui = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: dark ? .dark : .light))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        return AccentContrast.hex((Double(r), Double(g), Double(b)))
    }
    #endif
}

/// The falling flap, drawn from `progress` (0 to 1) so SwiftUI animates it frame by frame.
private struct FlipFlap: View, Animatable {
    var progress: Double
    let previous: Int
    let current: Int
    let half: (Int, Bool) -> AnyView

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        let falling = progress < 0.5
        // A slight shadow sweeps across the flap as it turns edge-on.
        let shade = 0.28 * sin(progress * .pi)
        ZStack {
            if falling {
                half(previous, true)
                    .overlay(Color.black.opacity(shade))
                    .rotation3DEffect(.degrees(-180 * progress), axis: (x: 1, y: 0, z: 0),
                                      anchor: .bottom, perspective: 0.5)
                    .frame(maxHeight: .infinity, alignment: .top)
            } else {
                half(current, false)
                    .overlay(Color.black.opacity(shade))
                    .rotation3DEffect(.degrees(180 * (1 - progress)), axis: (x: 1, y: 0, z: 0),
                                      anchor: .top, perspective: 0.5)
                    .frame(maxHeight: .infinity, alignment: .bottom)
            }
        }
    }
}

#Preview("Flip clock") {
    VStack(alignment: .leading, spacing: 20) {
        FlipClockView(date: Date().addingTimeInterval(3 * 86_400 + 2 * 3_600 + 30 * 60), accentHex: "#5856D6")
        FlipClockView(date: Date().addingTimeInterval(5 * 3_600 + 12 * 60 + 8), accentHex: "#FF2D55")
        FlipClockView(date: Date().addingTimeInterval(14), accentHex: "#FFCC00")
    }
    .padding()
}

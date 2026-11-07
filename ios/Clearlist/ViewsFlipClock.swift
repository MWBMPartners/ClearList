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
/// in the final day, each minute otherwise and whenever the system updates rarely),
/// plays the celebration at zero, and reads aloud as "Countdown: <text>".
struct FlipClockView: View {
    let date: Date
    let accent: Color
    var style: AppStyle = StyleStore.shared.style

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
            let showsSeconds = context.cadence <= .seconds || !luminanceReduced
            let face = FlipClockFace(to: date, now: context.date, showsSeconds: showsSeconds)
            let secondsLeft = date.timeIntervalSince(context.date)
            Group {
                if phase != .over {
                    if let face {
                        FlipClockFaceView(face: face, accent: accent, theme: Theme.theme(for: style),
                                          motion: .resolve(reduceMotion: reduceMotion),
                                          pulsing: FlipClockMotion.pulses(secondsLeft: secondsLeft, reduceMotion: reduceMotion))
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel("Countdown: \(EventText.liveCountdown(to: date, now: context.date, showsSeconds: showsSeconds) ?? face.text)")
                            .accessibilityAddTraits(.updatesFrequently)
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

    private var cardSize: CGSize { CGSize(width: fontSize * 0.84, height: fontSize * 1.18) }

    var body: some View {
        HStack(alignment: .top, spacing: 4) {
            ForEach(Array(face.groups.enumerated()), id: \.element.unit) { index, group in
                if index > 0 { colon }
                VStack(spacing: 4) {
                    HStack(spacing: 3) {
                        ForEach(Array(group.digits.enumerated()), id: \.offset) { position, digit in
                            FlipDigitCard(digit: digit, accent: accent, theme: theme, motion: motion,
                                          size: cardSize, fontSize: fontSize)
                                .id("\(group.unit.rawValue).\(group.digits.count - 1 - position)")
                        }
                    }
                    Text(group.unit.label)
                        .font(.app(size: 11, weight: .medium))
                        .textCase(theme.capitalHeaders ? .uppercase : nil)
                        .foregroundStyle(theme.textSecondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                }
                .scaleEffect(pulsing && group.unit == .seconds ? FlipClockMotion.pulseScale : 1)
                .animation(pulsing ? .easeOut(duration: 0.18) : nil, value: pulsing ? face.text : "")
            }
        }
        .fixedSize()
    }

    private var colon: some View {
        VStack(spacing: fontSize * 0.2) {
            Circle().frame(width: 3, height: 3)
            Circle().frame(width: 3, height: 3)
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
        Rectangle().fill(theme.canvas).frame(height: 1)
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
            .overlay(Color.black.opacity(top ? 0 : 0.07).clipShape(shape))
            .frame(height: size.height / 2, alignment: top ? .top : .bottom)
            .clipped()
    }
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
        FlipClockView(date: Date().addingTimeInterval(3 * 86_400 + 2 * 3_600 + 30 * 60), accent: .indigo)
        FlipClockView(date: Date().addingTimeInterval(5 * 3_600 + 12 * 60 + 8), accent: .pink)
        FlipClockView(date: Date().addingTimeInterval(14), accent: .orange)
    }
    .padding()
}

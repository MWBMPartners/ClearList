//
//  UtilitiesStyle.swift
//  Clearlist
//
//  The five looks the user picks in Settings ▸ Appearance ▸ Style: Native,
//  Ledger, Tint, Soft and Compact. A `Theme` holds one look's colours (each
//  following light and dark mode), fonts, shapes and layout choices; views read
//  `Theme.current`, and because `StyleStore` is observable, every view that
//  reads it redraws when the style changes.
//

import SwiftUI
import CoreText
import WidgetKit
#if canImport(UIKit) && !os(watchOS)
import UIKit
#endif

// MARK: - Style

/// The chosen style, saved on this device. `-ClearlistStyle <name>` on launch
/// (UI tests, screenshots) overrides it for that run.
@Observable
final class StyleStore {
    static let shared = StyleStore()
    static let defaultsKey = "clearlist.appStyle"

    var style: AppStyle {
        didSet {
            guard style != oldValue else { return }
            Theme.applyChrome()
            #if DEBUG && canImport(UIKit)
            // The screenshot tour changes looks in place and saves none of them.
            if StyleTour.isOn { return }
            #endif
            UserDefaults.standard.set(style.rawValue, forKey: Self.defaultsKey)
            Self.mirrorToWidgets()
        }
    }

    /// Writes the style to the App Group so widgets can follow it (docs/widgets/DESIGN.md W2), and redraws them
    /// when it changed. A device setting, not account data, so it is not scoped to an account.
    @discardableResult
    static func mirrorToWidgets(_ style: AppStyle = StyleStore.shared.style) -> Bool {
        let changed = AppGroupService.writeWidgetStyle(style.rawValue)
        if changed {
            WidgetCenter.shared.reloadAllTimelines()
            // The Watch follows the style too (W32): its context carries it.
            WatchConnectivityService.shared.sendListsToWatch()
            // Running Live Activities draw again in the new style (W2, §6.5).
            ShoppingActivityService.shared.restyle()
        }
        return changed
    }

    /// The user's pick in Settings: the style, and the home-screen icon that
    /// goes with it. Only a choice switches the icon (not tests or launch
    /// arguments): the system call can stall a test host's main thread.
    func choose(_ newStyle: AppStyle) {
        style = newStyle
        Self.applyAppIcon(for: newStyle)
    }

    /// Switches the home-screen icon to the style's. iOS confirms the change
    /// to the user itself; a failure just leaves the old icon.
    private static func applyAppIcon(for style: AppStyle) {
        #if canImport(UIKit) && !os(watchOS)
        Task { @MainActor in
            let app = UIApplication.shared
            guard app.supportsAlternateIcons,
                  app.alternateIconName != style.alternateIconName else { return }
            try? await app.setAlternateIconName(style.alternateIconName)
        }
        #endif
    }

    private init() {
        let arguments = ProcessInfo.processInfo.arguments
        if let index = arguments.firstIndex(of: "-ClearlistStyle"), index + 1 < arguments.count,
           let style = AppStyle(rawValue: arguments[index + 1]) {
            self.style = style
        } else {
            style = AppStyle(rawValue: UserDefaults.standard.string(forKey: Self.defaultsKey) ?? "") ?? .native
        }
    }
}

// MARK: - Fonts

enum AppFonts {
    /// Registers the bundled typefaces for this process (once, at launch).
    static func register() {
        let urls = (Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: nil) ?? [])
            + (Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: "Fonts") ?? [])
        guard !urls.isEmpty else { return }
        CTFontManagerRegisterFontURLs(urls as CFArray, .process, true, nil)
    }
}

// MARK: - Theme

extension Theme {
    /// The chosen style's theme (app process only: widgets read the mirrored style).
    static var current: Theme { theme(for: StyleStore.shared.style) }
}

extension Color {
    /// `RGB.textOnFill` for this colour as a fill, in the environment's light or dark mode: for a colour that isn't
    /// a list's (the receipt scanner's teal, a button's colour handed in).
    func textOnFill(in environment: EnvironmentValues) -> Color {
        let fill = resolve(in: environment)
        let luminance = 0.2126 * Double(fill.linearRed) + 0.7152 * Double(fill.linearGreen) + 0.0722 * Double(fill.linearBlue)
        return RGB.whiteReads(onLuminance: luminance) ? .white : .black
    }

    /// This colour as the track of a switch that is on: itself, or deeper where Apple's white knob wouldn't show on it
    /// (`RGB.shareUnderWhiteKnob`), as on every style's dark-mode accent and the paler list colours. Worked out as it is
    /// drawn: taken from the environment instead, a switch on screen as dark mode came on kept its light-mode answer.
    var underWhiteKnob: Color {
        #if canImport(UIKit) && !os(watchOS)
        let own = UIColor(self)
        return Color(UIColor { UIColor(Color(own.resolvedColor(with: $0)).deepenedUnderWhiteKnob(in: EnvironmentValues())) })
        #else
        return deepenedUnderWhiteKnob(in: EnvironmentValues())
        #endif
    }

    private func deepenedUnderWhiteKnob(in environment: EnvironmentValues) -> Color {
        let own = resolve(in: environment)
        let luminance = 0.2126 * Double(own.linearRed) + 0.7152 * Double(own.linearGreen) + 0.0722 * Double(own.linearBlue)
        let share = Float(RGB.shareUnderWhiteKnob(ofLuminance: luminance))
        guard share < 1 else { return self }
        return Color(Color.Resolved(colorSpace: .sRGBLinear, red: own.linearRed * share, green: own.linearGreen * share,
                                    blue: own.linearBlue * share, opacity: own.opacity))
    }
}

// MARK: - Font + Style

extension Font {
    /// A text style in the current style's typeface, scaling with Dynamic Type.
    static func app(_ textStyle: Font.TextStyle, weight: Font.Weight? = nil, design: Font.Design? = nil) -> Font {
        let theme = Theme.current
        let weight = weight ?? (textStyle == .headline ? .semibold : .regular)
        if design == .monospaced, let mono = theme.mono {
            return .custom(mono.name(for: weight), size: theme.size(of: textStyle), relativeTo: textStyle)
        }
        guard let sans = theme.sans else { return .system(textStyle, design: design, weight: weight) }
        return .custom(sans.name(for: theme.adjusted(weight)), size: theme.size(of: textStyle), relativeTo: textStyle)
    }

    /// A fixed size in the current style's typeface.
    static func app(size: CGFloat, weight: Font.Weight = .regular, design: Font.Design? = nil) -> Font {
        let theme = Theme.current
        if design == .monospaced, let mono = theme.mono {
            return .custom(mono.name(for: weight), fixedSize: size)
        }
        guard let sans = theme.sans else { return .system(size: size, weight: weight, design: design) }
        return .custom(sans.name(for: theme.adjusted(weight)), fixedSize: size)
    }

    /// Counts and meta: the style's monospace (Ledger, Compact), else its
    /// typeface with tabular digits.
    static func appNumber(size: CGFloat, weight: Font.Weight = .regular) -> Font {
        let theme = Theme.current
        if let mono = theme.mono { return .custom(mono.name(for: weight), fixedSize: size) }
        return app(size: size, weight: weight).monospacedDigit()
    }
}

/// `Font.app(size:)` that follows Dynamic Type: the size scales like `style` (picked from the size when not given).
private struct ScaledAppFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    let weight: Font.Weight
    let design: Font.Design?

    init(size: CGFloat, weight: Font.Weight, design: Font.Design?, style: Font.TextStyle?) {
        let style = style ?? Self.style(for: size)
        _size = ScaledMetric(wrappedValue: size, relativeTo: style)
        self.weight = weight
        self.design = design
    }

    static func style(for size: CGFloat) -> Font.TextStyle {
        switch size {
        case ..<12.5: .caption
        case ..<14: .footnote
        case ..<16: .subheadline
        case ..<20: .body
        case ..<26: .title3
        default: .title
        }
    }

    func body(content: Content) -> some View { content.font(.app(size: size, weight: weight, design: design)) }
}

/// `Font.appNumber(size:)` that follows Dynamic Type, as `ScaledAppFont` does for `Font.app(size:)`.
private struct ScaledAppNumberFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    let weight: Font.Weight

    init(size: CGFloat, weight: Font.Weight, style: Font.TextStyle?) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: style ?? ScaledAppFont.style(for: size))
        self.weight = weight
    }

    func body(content: Content) -> some View { content.font(.appNumber(size: size, weight: weight)) }
}

extension View {
    /// The current style's typeface at `size`, growing with Dynamic Type (use instead of `.font(.app(size:))`).
    func appFont(size: CGFloat, weight: Font.Weight = .regular, design: Font.Design? = nil,
                 relativeTo style: Font.TextStyle? = nil) -> some View {
        modifier(ScaledAppFont(size: size, weight: weight, design: design, style: style))
    }

    /// Counts and meta in the style's number face, growing with Dynamic Type (use instead of
    /// `.font(.appNumber(size:))` beside text that grows; a glyph in a fixed box keeps the fixed font).
    func appNumberFont(size: CGFloat, weight: Font.Weight = .regular,
                       relativeTo style: Font.TextStyle? = nil) -> some View {
        modifier(ScaledAppNumberFont(size: size, weight: weight, style: style))
    }

    /// A multicolour weather symbol that stays readable on a white card: the cloud's white gets a thin shade.
    func weatherGlyph() -> some View {
        symbolRenderingMode(.multicolor).shadow(color: .black.opacity(0.4), radius: 0.8)
    }
}

// MARK: - Styled screens

extension View {
    /// The current style's type, text colours and tint, from the app's root and
    /// each sheet's.
    func appStyled() -> some View {
        modifier(AppStyledModifier())
    }

    /// For a menu picker on a page where the style is changed, as Settings: Apple's button keeps the accent it was first
    /// drawn with, so a new one is drawn.
    func redrawnWithStyle() -> some View {
        modifier(RedrawnWithStyleModifier())
    }

    /// A List or Form on the style's canvas.
    func styledList() -> some View {
        modifier(StyledListModifier())
    }

    /// A row of a List or Form on the style's surface.
    func styledRow() -> some View {
        modifier(StyledRowModifier())
    }

    /// The main button of a group: Apple's prominent shape filled with the style's accent, and the ink that reads on it.
    /// Apple writes the label in white whatever the fill: on a dark-mode accent that was 1.1–2.9:1, a blank pill in Ledger
    /// and Tint. So never `.buttonStyle(.borderedProminent)` without its own ink (`StyleTests` looks). Before `.disabled`.
    func prominentButton() -> some View {
        modifier(ProminentButtonModifier())
    }

    /// The app's switches: Apple's own, on a track its white knob shows on. `tint` is the style's accent unless a page has
    /// a colour of its own (a list's); a switch's own `.tint` around this does nothing.
    ///
    /// A sheet doesn't always take a toggle style from the page that opened it, so each page sets it: `styledList()`,
    /// `styledCanvas()` and `appStyled()` do, and a page with a switch and none of those calls this (`StyleTests` looks).
    func styledSwitches(tint: Color? = nil) -> some View {
        toggleStyle(SwitchStyle()).transformEnvironment(\.switchTint) { if let tint { $0 = tint } }
    }

    /// An icon's column beside text: `width` at the standard text size and wider with it. In a fixed one the icon, which
    /// grows with the text, ran into the words.
    func iconColumn(_ width: CGFloat) -> some View {
        modifier(IconColumnModifier(width: width))
    }

    /// Every Stepper's look. Apple paints its track, and a − or + that can go no further, in the deepest text level set on
    /// the page: with the style's three, the track was a heavy grey and the stopped − vanished into it. Given the main
    /// colour alone, Apple works both out.
    func styledStepper() -> some View {
        foregroundStyle(Theme.current.text)
    }

    /// A non-list screen on the style's canvas.
    func styledCanvas() -> some View {
        background(Theme.current.canvas.ignoresSafeArea()).styledSwitches()
    }

    /// A card inside a list row or on the canvas: the style's corner radius, and (outside Native, whose cards stand
    /// out on their own) a hairline, so Ledger's flat white and Tint's near-white cards still read as cards.
    func styledCard(fill: Color? = nil) -> some View {
        modifier(StyledCardModifier(fill: fill))
    }

    /// The shape of a big button: filled for the main one, outlined for any other. The outline shows on a card and on the
    /// page in every style; `field` alone is the page's own colour in Native and Soft.
    func bigButtonShape(fill: Color?) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous)
        return background(fill ?? theme.surface, in: shape)
            .overlay { if fill == nil { shape.strokeBorder(theme.accent, lineWidth: 1) } }
            .contentShape(shape)
    }
}

private struct StyledCardModifier: ViewModifier {
    let fill: Color?
    func body(content: Content) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        content
            .background(fill ?? theme.surface, in: shape)
            .overlay {
                if theme.style != .native { shape.strokeBorder(theme.separator, lineWidth: 1) }
            }
    }
}

private struct ProminentButtonModifier: ViewModifier {
    @Environment(\.isEnabled) private var isEnabled

    func body(content: Content) -> some View {
        let theme = Theme.current
        content
            .buttonStyle(.borderedProminent)
            .tint(theme.accentFill)
            .foregroundStyle(isEnabled ? theme.onAccentFill : theme.textSecondary)
    }
}

extension EnvironmentValues {
    /// A page's own colour for its switches; the style's accent when nil.
    @Entry fileprivate var switchTint: Color?
}

/// Apple paints a switch's knob white whatever the track. On a dark-mode accent that was 1.1–2.9:1 (in Ledger and Tint a
/// white pill with nothing in it), so a pale track is deepened until the knob shows. Only the tint is set: a toggle in a
/// menu stays a ticked menu item.
private struct SwitchStyle: ToggleStyle {
    @Environment(\.switchTint) private var tint

    func makeBody(configuration: Configuration) -> some View {
        Toggle(configuration).tint((tint ?? Theme.current.accent).underWhiteKnob)
    }
}

private struct RedrawnWithStyleModifier: ViewModifier {
    @State private var drawn = StyleStore.shared.style

    func body(content: Content) -> some View {
        content
            .id(drawn)
            // A moment later: drawn in the same turn, the new button still took the last style's accent.
            .onChange(of: StyleStore.shared.style) { _, style in
                Task { drawn = style }
            }
    }
}

private struct IconColumnModifier: ViewModifier {
    @ScaledMetric var width: CGFloat

    func body(content: Content) -> some View {
        content.frame(width: width)
    }
}

/// Buttons side by side, or one under another when the text is too large for that; in a plain row each was cut short.
struct AdaptiveButtons<Content: View>: View {
    var spacing: CGFloat?
    @ViewBuilder var content: Content

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: spacing) { content }
            // At their full height: squeezed, a long label was cut short and the buttons ran over each other.
            VStack(alignment: .leading, spacing: spacing) { content }.fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct AppStyledModifier: ViewModifier {
    func body(content: Content) -> some View {
        let theme = Theme.current
        // Native's main text colour is the system's. Given as a colour, iOS 27's glass bars read it as it is in light mode:
        // black icons on a dark bar. The system's own level looks the same and adapts.
        let text = theme.style == .native ? AnyShapeStyle(.primary) : AnyShapeStyle(theme.text)
        content
            .font(.app(.body))
            .foregroundStyle(text, theme.textSecondary, theme.textTertiary)
            .tint(theme.accent)
            .styledSwitches()
    }
}

private struct StyledListModifier: ViewModifier {
    func body(content: Content) -> some View {
        content
            .scrollContentBackground(.hidden)
            .background(Theme.current.canvas.ignoresSafeArea())
            .barsStayPut()
            .styledSwitches()
    }
}

extension View {
    /// Keeps a screen's navigation bar, and with it Save, Done and Cancel, on screen while its list scrolls.
    ///
    /// iOS 27 lets a navigation bar minimise as a list scrolls (`.automatic`). On the closed iPhone Duo's narrow,
    /// short outer display it does: scroll a form with the keyboard up (a field further down is revealed) and the
    /// whole bar goes, Save with it, so a person typing can't save until they scroll back to the top. A confirm
    /// action must always be reachable, so the bar never minimises. Other phones are unchanged.
    func barsStayPut() -> some View {
        modifier(BarsStayPutModifier())
    }
}

private struct BarsStayPutModifier: ViewModifier {
    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 27.0, *) {
            content.toolbarMinimizationBehavior(.never, for: .navigationBar)
        } else {
            content
        }
        #else
        content
        #endif
    }
}

private struct StyledRowModifier: ViewModifier {
    func body(content: Content) -> some View {
        let theme = Theme.current
        content
            // Tint's canvas is white: its grouped rows take the field grey to stand out.
            .listRowBackground(theme.style == .tint ? theme.field : theme.surface)
            .listRowSeparatorTint(theme.separator)
    }
}

// MARK: - System chrome (navigation bars, segmented controls)

extension Theme {
    /// Points UIKit chrome at the current style's typeface, including bars
    /// already on screen. Called at launch and whenever the style changes.
    static func applyChrome() {
        #if canImport(UIKit) && !os(watchOS)
        let theme = current
        let title: [NSAttributedString.Key: Any] = [.font: theme.uiFont(size: 17, weight: .semibold)]
        let large: [NSAttributedString.Key: Any] = [.font: theme.uiFont(size: 34, weight: .bold)]
        UINavigationBar.appearance().titleTextAttributes = title
        UINavigationBar.appearance().largeTitleTextAttributes = large
        for state in [UIControl.State.normal, .selected] {
            UISegmentedControl.appearance().setTitleTextAttributes(
                [.font: theme.uiFont(size: 13, weight: state == .selected ? .semibold : .medium)], for: state)
        }
        for scene in UIApplication.shared.connectedScenes {
            for window in (scene as? UIWindowScene)?.windows ?? [] {
                restyle(window, title: title, large: large)
            }
        }
        #endif
    }

    #if canImport(UIKit) && !os(watchOS)
    private static func restyle(_ view: UIView, title: [NSAttributedString.Key: Any], large: [NSAttributedString.Key: Any]) {
        if let bar = view as? UINavigationBar {
            bar.titleTextAttributes = title
            bar.largeTitleTextAttributes = large
            bar.setNeedsLayout()
        }
        for subview in view.subviews { restyle(subview, title: title, large: large) }
    }

    func uiFont(size: CGFloat, weight: UIFont.Weight) -> UIFont {
        guard let sans else { return .systemFont(ofSize: size, weight: weight) }
        let fontWeight: Font.Weight
        switch weight {
        case .light: fontWeight = .light
        case .medium: fontWeight = .medium
        case .semibold: fontWeight = .semibold
        case .bold, .heavy, .black: fontWeight = .bold
        default: fontWeight = .regular
        }
        return UIFont(name: sans.name(for: adjusted(fontWeight)), size: size) ?? .systemFont(ofSize: size, weight: weight)
    }
    #endif
}

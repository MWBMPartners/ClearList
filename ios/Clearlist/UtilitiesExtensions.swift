//
//  Extensions.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftUI

// MARK: - Color + Semantic System Colors
//
// Problem: Color(.systemBackground) shorthand fails in Xcode 26 SDK — the type
// checker can't resolve UIColor members without explicit context. Additionally,
// Xcode may compile this target for macOS destinations (e.g. "My Mac (Designed
// for iPad)") where UIKit doesn't exist. Both platforms are handled here so
// every source file compiles cleanly everywhere.

#if canImport(UIKit) && !os(watchOS)
import UIKit
extension Color {
    static let systemBackground          = Color(UIColor.systemBackground)
    static let secondarySystemBackground = Color(UIColor.secondarySystemBackground)
    static let systemGroupedBackground   = Color(UIColor.systemGroupedBackground)
    static let systemFill                = Color(UIColor.systemFill)
    static let systemGray3               = Color(UIColor.systemGray3)
    static let systemGray4               = Color(UIColor.systemGray4)
}
#elseif os(watchOS)
extension Color {
    static let systemBackground          = Color.black
    static let secondarySystemBackground = Color(white: 0.11)
    static let systemGroupedBackground   = Color.black
    static let systemFill                = Color(white: 0.24)
    static let systemGray3               = Color(white: 0.43)
    static let systemGray4               = Color(white: 0.37)
}
#elseif canImport(AppKit)
import AppKit
extension Color {
    static let systemBackground          = Color(NSColor.windowBackgroundColor)
    static let secondarySystemBackground = Color(NSColor.controlBackgroundColor)
    static let systemGroupedBackground   = Color(NSColor.windowBackgroundColor)
    static let systemFill                = Color(NSColor.controlColor)
    static let systemGray3               = Color(NSColor.systemGray).opacity(0.5)
    static let systemGray4               = Color(NSColor.systemGray).opacity(0.35)
}
#endif

// MARK: - Color + Hex

extension Color {
    /// Creates a Color from a hex string, e.g. "#FF6B00" or "FF6B00".
    init(hex: String) {
        let hex = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var int: UInt64 = 0
        Scanner(string: hex).scanHexInt64(&int)
        let a, r, g, b: UInt64
        switch hex.count {
        case 3:  // #RGB shorthand
            (a, r, g, b) = (255, (int >> 8) * 17, (int >> 4 & 0xF) * 17, (int & 0xF) * 17)
        case 6:  // #RRGGBB
            (a, r, g, b) = (255, int >> 16, int >> 8 & 0xFF, int & 0xFF)
        case 8:  // #AARRGGBB
            (a, r, g, b) = (int >> 24, int >> 16 & 0xFF, int >> 8 & 0xFF, int & 0xFF)
        default:
            (a, r, g, b) = (255, 128, 128, 128)
        }
        self.init(
            .sRGB,
            red:     Double(r) / 255,
            green:   Double(g) / 255,
            blue:    Double(b) / 255,
            opacity: Double(a) / 255
        )
    }
}

// MARK: - Color + Light/Dark

extension Color {
    /// A colour that follows light and dark mode, from two hex strings.
    /// watchOS is always dark.
    init(light: String, dark: String) {
        #if canImport(UIKit) && !os(watchOS)
        let light = UIColor(Color(hex: light)), dark = UIColor(Color(hex: dark))
        self.init(UIColor { $0.userInterfaceStyle == .dark ? dark : light })
        #elseif canImport(AppKit)
        let light = NSColor(Color(hex: light)), dark = NSColor(Color(hex: dark))
        self.init(NSColor(name: nil) { $0.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light })
        #else
        self.init(hex: dark)
        #endif
    }
}

// MARK: - Warning text (bills)

/// Orange as TEXT: the system orange is 2.0:1 on the pale orange row highlight and 2.2:1 on white, short of
/// WCAG AA's 4.5:1. Light mode uses #B35300 (4.58:1 on the highlighted row #FFF2E0, 5.06:1 on white); dark mode
/// keeps the system orange (#FF9F0A). The bright orange stays for fills and bars, which aren't text.
enum WarningTextColor {
    static let lightHex = "#B35300"
    static let darkHex = "#FF9F0A"
}

extension Color {
    static let warningText = Color(light: WarningTextColor.lightHex, dark: WarningTextColor.darkHex)
}

// MARK: - UIImage + JPEG Compression

#if canImport(UIKit)
extension UIImage {
    /// Compresses the image to JPEG, iteratively reducing quality until the data
    /// fits within `maxBytes`. Returns `nil` only if encoding fails entirely.
    nonisolated func compressedJPEG(maxBytes: Int = 1_048_576, initialQuality: CGFloat = 0.6) -> Data? {
        var quality = initialQuality
        while quality > 0.1 {
            if let data = jpegData(compressionQuality: quality), data.count <= maxBytes {
                return data
            }
            quality -= 0.1
        }
        return jpegData(compressionQuality: 0.1)
    }
}
#endif

#if canImport(UIKit) && !os(watchOS)
extension View {
    /// Decimal and number pads have no return key; this stands a Done button
    /// just above the keyboard while it is up. Apply once per screen.
    ///
    /// The screen draws it in its own bottom inset rather than as a
    /// `.keyboard` toolbar. That toolbar is a UIKit input accessory, and on
    /// iOS 26 a keyboard carrying one is reported, as it goes, hidden to a
    /// frame still 82 pt on screen (the bar and the home indicator). SwiftUI
    /// then takes those 82 pt off the next keyboard, on any screen, until a
    /// keyboard goes down normally: a new list's focused add bar, or any add
    /// bar after Item Details closed with its keyboard up, sat under the
    /// keyboard's suggestion bar.
    @available(iOSApplicationExtension, unavailable)
    func keyboardDoneButton() -> some View {
        modifier(KeyboardDoneBar())
    }
}

/// `keyboardDoneButton()`'s Done, at the trailing edge just above the
/// keyboard, where the system puts a keyboard toolbar's.
@available(iOSApplicationExtension, unavailable)
private struct KeyboardDoneBar: ViewModifier {
    @State private var keyboardUp = false

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if keyboardUp {
                    HStack {
                        Spacer()
                        Button("Done") {
                            UIApplication.shared.sendAction(
                                #selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil
                            )
                        }
                        .fontWeight(.semibold)
                        .buttonStyle(.glass)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .transition(.opacity)
                }
            }
            .animation(.easeOut(duration: 0.2), value: keyboardUp)
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
                keyboardUp = true
            }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
                keyboardUp = false
            }
    }
}

extension UIImage {
    /// JPEG for receipt parsing. Claude downsamples anything past ~1600px, so
    /// a full-resolution camera photo only costs upload time. Encoding runs off
    /// the main actor because it takes long enough to freeze the UI.
    func receiptUploadJPEG(maxDimension: CGFloat = 2000, maxBytes: Int = 4_194_304) async -> Data? {
        await Task.detached(priority: .userInitiated) { [self] in
            let longest = max(size.width, size.height)
            var source = self
            if longest > maxDimension {
                let scale = maxDimension / longest
                // At least 1×1: a very thin panorama would otherwise round to a zero-sized canvas.
                let target = CGSize(width: max(1, (size.width * scale).rounded()),
                                    height: max(1, (size.height * scale).rounded()))
                let format = UIGraphicsImageRendererFormat.default()
                format.scale = 1
                source = UIGraphicsImageRenderer(size: target, format: format).image { _ in
                    self.draw(in: CGRect(origin: .zero, size: target))
                }
            }
            return source.compressedJPEG(maxBytes: maxBytes, initialQuality: 0.85)
        }.value
    }
}
#endif

// MARK: - Haptic Feedback

#if canImport(UIKit) && !os(watchOS)
enum HapticFeedback {
    static func impact(_ style: UIImpactFeedbackGenerator.FeedbackStyle = .medium) {
        UIImpactFeedbackGenerator(style: style).impactOccurred()
    }
    static func notification(_ type: UINotificationFeedbackGenerator.FeedbackType) {
        UINotificationFeedbackGenerator().notificationOccurred(type)
    }
}
#endif

// MARK: - Shake Detection

#if canImport(UIKit) && !os(watchOS)
extension Notification.Name {
    static let deviceDidShake = Notification.Name("clearlist.deviceDidShake")
}

extension UIWindow {
    // Motion events climb the responder chain to the window whichever view is
    // first responder, so shakes still arrive while a text field has focus.
    open override func motionEnded(_ motion: UIEvent.EventSubtype, with event: UIEvent?) {
        super.motionEnded(motion, with: event)
        if motion == .motionShake {
            NotificationCenter.default.post(name: .deviceDidShake, object: nil)
        }
    }
}

extension View {
    /// Calls `action` when the device is shaken. iOS only.
    func onShake(_ action: @escaping () -> Void) -> some View {
        onReceive(NotificationCenter.default.publisher(for: .deviceDidShake)) { _ in action() }
    }
}
#endif

// MARK: - Presented While Set

extension Binding {
    /// True while the optional holds something; dismissing empties it.
    func isPresent<T>() -> Binding<Bool> where Value == T? {
        Binding<Bool>(get: { wrappedValue != nil }, set: { if !$0 { wrappedValue = nil } })
    }
}

// MARK: - Error Alert

extension View {
    /// Says what went wrong; OK empties the message.
    func errorAlert(_ title: LocalizedStringKey, _ message: Binding<String?>) -> some View {
        alert(title, isPresented: message.isPresent()) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(message.wrappedValue ?? "")
        }
    }
}

// MARK: - Inline Titles

extension View {
    /// The small title beside Back. iOS only.
    func inlineTitle() -> some View {
        #if canImport(UIKit)
        navigationBarTitleDisplayMode(.inline)
        #else
        self
        #endif
    }
}

// MARK: - Keyboard Types

extension View {
    func decimalKeyboard() -> some View {
        #if canImport(UIKit) && !os(watchOS)
        keyboardType(.decimalPad)
        #else
        self
        #endif
    }

    func numberKeyboard() -> some View {
        #if canImport(UIKit) && !os(watchOS)
        keyboardType(.numberPad)
        #else
        self
        #endif
    }

    /// For links: the URL keys, and no capital at the start.
    func urlKeyboard() -> some View {
        #if canImport(UIKit) && !os(watchOS)
        keyboardType(.URL)
            .textInputAutocapitalization(.never)
        #else
        self
        #endif
    }
}

// MARK: - Stored Values

nonisolated extension UserDefaults {
    /// What `setJSON` stored under `key`; nil when there is nothing, or nothing readable.
    func json<T: Decodable>(_ type: T.Type, forKey key: String) -> T? {
        data(forKey: key).flatMap { try? JSONDecoder().decode(type, from: $0) }
    }

    func setJSON<T: Encodable>(_ value: T, forKey key: String) {
        if let data = try? JSONEncoder().encode(value) { set(data, forKey: key) }
    }

    /// One action's part of the dictionary under `key`, by the action's lowercased id.
    func entry<T>(_ action: UUID, in key: String) -> T? {
        (dictionary(forKey: key) as? [String: T])?[action.uuidString.lowercased()]
    }

    /// nil takes the action out.
    func setEntry<T>(_ value: T?, for action: UUID, in key: String) {
        var all = dictionary(forKey: key) as? [String: T] ?? [:]
        all[action.uuidString.lowercased()] = value
        set(all, forKey: key)
    }
}

// MARK: - Date + Relative Formatting

extension Date {
    /// A human-readable relative time string, e.g. "2 hr. ago", "in 5 min.".
    var relativeFormatted: String {
        Self.relativeFormatter.localizedString(for: self, relativeTo: .now)
    }

    /// Shared so list rows and cards don't build a formatter per render.
    static let relativeFormatter: RelativeDateTimeFormatter = {
        let formatter = RelativeDateTimeFormatter()
        formatter.unitsStyle = .abbreviated
        return formatter
    }()
}

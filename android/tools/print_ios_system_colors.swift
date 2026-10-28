// Prints UIKit's system colours as the iOS simulator resolves them, light and dark, for
// `SystemColors` in :core:designsystem (SwiftUI's .blue, .green, .orange, .red, .teal and .gray are these).
//
//   xcrun -sdk iphonesimulator swiftc -target arm64-apple-ios26.0-simulator tools/print_ios_system_colors.swift -o /tmp/syscolors
//   xcrun simctl spawn <booted simulator UDID> /tmp/syscolors
import UIKit

func hex(_ c: UIColor) -> String {
    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
    c.getRed(&r, green: &g, blue: &b, alpha: &a)
    func byte(_ v: CGFloat) -> Int { Int((max(0, min(1, v)) * 255).rounded()) }
    return String(format: "#%02X%02X%02X a=%.3f", byte(r), byte(g), byte(b), a)
}

let named: [(String, UIColor)] = [
    ("systemBlue", .systemBlue), ("systemGreen", .systemGreen), ("systemOrange", .systemOrange),
    ("systemRed", .systemRed), ("systemTeal", .systemTeal), ("systemGray", .systemGray),
    ("systemGray3", .systemGray3), ("systemGray4", .systemGray4), ("systemFill", .systemFill),
    ("secondarySystemFill", .secondarySystemFill), ("tertiaryLabel", .tertiaryLabel),
    ("systemBackground", .systemBackground), ("secondarySystemBackground", .secondarySystemBackground),
    ("systemGroupedBackground", .systemGroupedBackground), ("separator", .separator),
    ("label", .label), ("secondaryLabel", .secondaryLabel), ("placeholderText", .placeholderText),
    ("systemYellow", .systemYellow), ("systemPink", .systemPink),
]
for (name, color) in named {
    let light = color.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light))
    let dark = color.resolvedColor(with: UITraitCollection(userInterfaceStyle: .dark))
    print("\(name) light \(hex(light)) dark \(hex(dark))")
}

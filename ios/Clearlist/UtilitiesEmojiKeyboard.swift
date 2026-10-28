//
//  UtilitiesEmojiKeyboard.swift
//  Clearlist
//
//  A hidden text field that opens straight onto the system emoji keyboard —
//  every emoji, with the keyboard's own search — and reports the one tapped.
//

#if canImport(UIKit) && !os(watchOS)
import SwiftUI
import UIKit

struct EmojiKeyboardField: UIViewRepresentable {
    let onPick: (String) -> Void

    func makeUIView(context: Context) -> EmojiTextField {
        let field = EmojiTextField()
        field.delegate = context.coordinator
        field.tintColor = .clear
        field.accessibilityLabel = "Emoji"
        DispatchQueue.main.async { field.becomeFirstResponder() }
        return field
    }

    func updateUIView(_ field: EmojiTextField, context: Context) {
        context.coordinator.onPick = onPick
    }

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    final class Coordinator: NSObject, UITextFieldDelegate {
        var onPick: (String) -> Void

        init(onPick: @escaping (String) -> Void) { self.onPick = onPick }

        /// Takes the last emoji typed and keeps the field empty; letters from
        /// another keyboard are ignored.
        func textField(_ textField: UITextField, shouldChangeCharactersIn range: NSRange,
                       replacementString string: String) -> Bool {
            if let emoji = string.last(where: \.isEmoji) { onPick(String(emoji)) }
            return false
        }
    }
}

/// Asks for the emoji keyboard rather than the user's last one.
final class EmojiTextField: UITextField {
    override var textInputContextIdentifier: String? { "" }

    override var textInputMode: UITextInputMode? {
        UITextInputMode.activeInputModes.first { $0.primaryLanguage == "emoji" } ?? super.textInputMode
    }
}

extension Character {
    /// Shown as an emoji: a single emoji-presentation scalar (😀), or a sequence
    /// with an emoji in it (❤️, 👍🏽, 👨‍👩‍👧).
    var isEmoji: Bool {
        guard let first = unicodeScalars.first else { return false }
        return first.properties.isEmojiPresentation
            || (unicodeScalars.count > 1 && unicodeScalars.contains { $0.properties.isEmoji && $0.value > 0x238C })
    }
}
#endif

//
//  ViewsComponentsAIHintBanner.swift
//  Clearlist
//
//  Reusable dismissible banner for AI integration hints.
//  Only shows when AI & Automation is enabled in Settings.
//

import SwiftUI

struct AIHintBanner: View {
    let message: String
    let dismissKey: String

    private static let aiSuite = UserDefaults(suiteName: AppGroup.identifier)

    @AppStorage private var isDismissed: Bool

    init(message: String, dismissKey: String) {
        self.message = message
        self.dismissKey = dismissKey
        self._isDismissed = AppStorage(wrappedValue: false, dismissKey, store: AIHintBanner.aiSuite)
    }

    var body: some View {
        if AISettings.isEnabled && !isDismissed {
            HStack(spacing: 8) {
                Image(systemName: "sparkles")
                    .font(.system(size: 14))
                    .foregroundStyle(.yellow)
                Text(message)
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    withAnimation { isDismissed = true }
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.tertiary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .padding(.vertical, -12)
                .accessibilityLabel("Dismiss Tip")
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
            .padding(.horizontal)
        }
    }
}

//
//  CollaboratorAvatars.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Avatar Circle

/// A collaborator's initial on their palette colour. Decorative: every use shows the name beside it.
struct AvatarCircle: View {
    let name: String
    let colorHex: String
    var size: CGFloat = 26

    var body: some View {
        Text(String(name.prefix(1)).uppercased())
            .font(.system(size: size * 0.4, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(Color(hex: colorHex), in: Circle())
            .accessibilityHidden(true)
    }
}

// MARK: - Collaborator Avatars View

/// Overlapping avatar stack showing CloudKit share participants.
/// Shows up to `maxVisible` avatars, then a "+N" overflow bubble.
struct CollaboratorAvatarsView: View {
    let participants: [Collaborator]
    var avatarSize: CGFloat = 26
    var maxVisible: Int = 3

    var body: some View {
        // prefix(_:) traps on a negative count.
        let visible = Array(participants.prefix(max(0, maxVisible)))
        let overflow = participants.count - visible.count
        HStack(spacing: -(avatarSize * 0.3)) {
            // By position: a member listed twice by the server must not repeat a ForEach id.
            ForEach(Array(visible.enumerated()), id: \.offset) { index, p in
                AvatarCircle(name: p.name, colorHex: p.avatarColorHex, size: avatarSize)
                    .overlay(Circle().stroke(Color.systemBackground, lineWidth: 1.5))
                    .zIndex(Double(maxVisible - index))
            }
            if overflow > 0 {
                overflowView(count: overflow)
            }
        }
    }

    private func overflowView(count: Int) -> some View {
        ZStack {
            Circle()
                .fill(Color.secondarySystemBackground)
            Text("+\(count)")
                .font(.system(size: avatarSize * 0.32, weight: .bold))
                .foregroundStyle(.secondary)
        }
        .frame(width: avatarSize, height: avatarSize)
        .overlay(Circle().stroke(Color.systemBackground, lineWidth: 1.5))
        .accessibilityHidden(true)
    }
}

//
//  CollaboratorAvatars.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import Combine

// MARK: - Collaborator Avatars View

/// Overlapping avatar stack showing CloudKit share participants.
/// Shows up to `maxVisible` avatars, then a "+N" overflow bubble.
struct CollaboratorAvatarsView: View {
    let participants: [Collaborator]
    var avatarSize: CGFloat = 26
    var maxVisible: Int = 3

    var body: some View {
        let visible = Array(participants.prefix(maxVisible))
        let overflow = participants.count - visible.count
        HStack(spacing: -(avatarSize * 0.3)) {
            ForEach(Array(visible.enumerated()), id: \.element.id) { index, p in
                avatarView(p)
                    .zIndex(Double(maxVisible - index))
            }
            if overflow > 0 {
                overflowView(count: overflow)
            }
        }
    }

    private func avatarView(_ p: Collaborator) -> some View {
        ZStack {
            Circle()
                .fill(Color(hex: p.avatarColorHex))
            Text(p.initial)
                .font(.system(size: avatarSize * 0.38, weight: .bold))
                .foregroundStyle(.white)
        }
        .frame(width: avatarSize, height: avatarSize)
        .overlay(Circle().stroke(Color.systemBackground, lineWidth: 1.5))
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
    }
}

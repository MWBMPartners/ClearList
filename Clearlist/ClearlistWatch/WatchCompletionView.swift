//
//  WatchCompletionView.swift
//  ClearlistWatch
//
//  Shown when all items in a list are checked off.
//  Displays a celebratory animation.
//

import SwiftUI

struct WatchCompletionView: View {
    let listName: String
    let emoji: String

    @State private var animateScale = false

    var body: some View {
        VStack(spacing: 16) {
            Text(emoji)
                .font(.system(size: 44))
                .scaleEffect(animateScale ? 1.2 : 1.0)

            Text("All Done!")
                .font(.headline)

            Text("\(listName) is complete")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .onAppear {
            withAnimation(.spring(response: 0.5, dampingFraction: 0.6)) {
                animateScale = true
            }
        }
    }
}

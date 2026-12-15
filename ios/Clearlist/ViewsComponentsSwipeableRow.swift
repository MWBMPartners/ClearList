//
//  ViewsComponentsSwipeableRow.swift
//  Clearlist
//
//  Swipe-to-confirm row wrapper for Shopping Mode.
//  Swipe right to check an item, swipe left to uncheck a collected item.
//  Used instead of tap to prevent accidental purchases.
//

import SwiftUI

struct SwipeableShoppingRow<Content: View>: View {
    let isChecked: Bool
    var isEnabled: Bool = true
    let onSwipeConfirm: () -> Void
    @ViewBuilder let content: () -> Content

    @State private var dragOffset: CGFloat = 0
    @State private var isConfirming = false

    private let checkThreshold: CGFloat = 80
    private let uncheckThreshold: CGFloat = -80

    var body: some View {
        ZStack(alignment: .leading) {
            revealedBackground
            content()
                .offset(x: dragOffset)
                .gesture(swipeGesture, including: isEnabled ? .all : .subviews)
        }
        .clipped()
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isChecked ? .isSelected : [])
        .accessibilityAction(named: isChecked ? "Uncollect" : "Collect") {
            guard isEnabled else { return }
            onSwipeConfirm()
        }
    }

    // MARK: - Gesture

    private var swipeGesture: some Gesture {
        DragGesture(minimumDistance: 20, coordinateSpace: .local)
            .onChanged { value in
                guard !isConfirming else { return }
                let translation = value.translation.width

                if isChecked {
                    // Only allow left swipe for unchecking
                    dragOffset = min(0, translation)
                } else {
                    // Only allow right swipe for checking
                    dragOffset = max(0, translation)
                }
            }
            .onEnded { _ in
                guard !isConfirming else { return }

                if !isChecked && dragOffset >= checkThreshold {
                    confirmSwipe(slideDirection: 1)
                } else if isChecked && dragOffset <= uncheckThreshold {
                    confirmSwipe(slideDirection: -1)
                } else {
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                        dragOffset = 0
                    }
                }
            }
    }

    // MARK: - Revealed Background

    @ViewBuilder
    private var revealedBackground: some View {
        if !isChecked && dragOffset > 0 {
            HStack(spacing: 12) {
                Image(systemName: "checkmark.circle.fill")
                    .appFont(size: 28, weight: .bold)
                    .foregroundStyle(.white)
                if dragOffset >= checkThreshold {
                    Text("Collect")
                        .appFont(size: 17, weight: .bold)
                        .foregroundStyle(.white)
                }
                Spacer()
            }
            .padding(.leading, 24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            // A deeper green than the system's, so the white label reads (4.4:1, large bold text; 2.2:1 before).
            .background(Color(hex: "#248A3D"))
        } else if isChecked && dragOffset < 0 {
            HStack(spacing: 12) {
                Spacer()
                if dragOffset <= uncheckThreshold {
                    Text("Uncollect")
                        .appFont(size: 17, weight: .bold)
                        .foregroundStyle(.white)
                }
                Image(systemName: "arrow.uturn.backward.circle.fill")
                    .appFont(size: 28, weight: .bold)
                    .foregroundStyle(.white)
            }
            .padding(.trailing, 24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            // A deeper orange than the system's, so the white label reads (5.1:1; 2.2:1 before).
            .background(Color(hex: "#B35300"))
        } else {
            Color.clear
        }
    }

    // MARK: - Confirm

    private func confirmSwipe(slideDirection: CGFloat) {
        isConfirming = true
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.medium)
        #endif
        withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) {
            dragOffset = slideDirection * 500
        }
        // Single delayed reset: fire callback after slide animation starts,
        // then reset state in one dispatch instead of nesting two.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
            onSwipeConfirm()
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
            dragOffset = 0
            isConfirming = false
        }
    }
}

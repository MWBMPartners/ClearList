//
//  ViewsComponentsFlowLayout.swift
//  Clearlist
//
//  Wraps chips/tags onto as many rows as the proposed width needs.
//

import SwiftUI

/// Places subviews left to right at their ideal size, starting a new row when the
/// next one would overflow the proposed width. Reports the width the rows use.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(in: proposal.width ?? .infinity, subviews: subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let positions = arrange(in: bounds.width, subviews: subviews).positions
        for (subview, position) in zip(subviews, positions) {
            subview.place(at: CGPoint(x: bounds.minX + position.x, y: bounds.minY + position.y),
                          proposal: ProposedViewSize(Self.usableSize(subview.sizeThatFits(.unspecified), maxWidth: bounds.width)))
        }
    }

    private func arrange(in maxWidth: CGFloat, subviews: Subviews) -> (size: CGSize, positions: [CGPoint]) {
        var positions: [CGPoint] = []
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0
        var usedWidth: CGFloat = 0

        for subview in subviews {
            let size = Self.usableSize(subview.sizeThatFits(.unspecified), maxWidth: maxWidth)
            if x > 0 && x + size.width > maxWidth {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            positions.append(CGPoint(x: x, y: y))
            usedWidth = max(usedWidth, x + size.width)
            rowHeight = max(rowHeight, size.height)
            x += size.width + spacing
        }
        return (CGSize(width: usedWidth, height: y + rowHeight), positions)
    }

    /// A subview's ideal size, finite and no wider than the row: a flexible subview
    /// reports infinity, and an infinite layout size breaks the whole hierarchy.
    static func usableSize(_ size: CGSize, maxWidth: CGFloat) -> CGSize {
        let widthLimit = maxWidth.isFinite ? max(maxWidth, 0) : 10_000
        let width = size.width.isFinite ? min(max(size.width, 0), widthLimit) : widthLimit
        let height = size.height.isFinite ? max(size.height, 0) : 0
        return CGSize(width: width, height: height)
    }
}

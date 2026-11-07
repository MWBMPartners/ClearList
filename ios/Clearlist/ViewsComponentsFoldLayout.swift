//
//  ViewsComponentsFoldLayout.swift
//  Clearlist
//
//  Layouts for a half-folded iPhone Duo. Held like a laptop (the crease
//  across), the upright top half shows what you look at and the flat bottom
//  half what you touch; a book fold (the crease down) puts them side by side.
//  Closed or fully open, a screen keeps its usual layout.
//
//  Built on SwiftUI's ArrangementView with the overlay style: it lays the
//  primary view over the secondary one until the device part-folds, then puts
//  the primary after the fold (bottom or trailing) and the secondary before
//  it (top or leading). The fold and the camera come from the view's reserved
//  regions, never from the device model or its orientation. Before iOS 27.1
//  there are no reserved regions, so every screen stays as it was.
//

import SwiftUI

// MARK: - Decisions (pure, unit-tested)

/// How a view sits against the fold of the display it's on.
nonisolated enum FoldPosture: Equatable, Sendable {
    /// No active fold crosses the view: closed, fully open, or not a foldable.
    case flat
    /// A fold runs across the view: the top half stands up, the bottom lies flat.
    case laptop
    /// A fold runs down the view: two pages side by side.
    case book

    var isFolded: Bool { self != .flat }
}

/// Which side of a fold a piece of content keeps.
nonisolated enum FoldSide: Equatable, Sendable {
    /// Above or leading: an overlay arrangement's secondary view.
    case before
    /// Below or trailing: an overlay arrangement's primary view.
    case after
}

nonisolated enum FoldLayout {
    /// The least a fold must leave on each side to divide a view in two. A
    /// fold nearer an edge than this (a sheet whose edge reaches into the
    /// hinge) only trims that edge.
    static let minimumPart: CGFloat = 120

    /// The posture of a view of `size` given the frames of the active folds
    /// (`.division` regions) in its own coordinates. Only a fold that divides
    /// the view counts; one beside it or at its edge doesn't.
    static func posture(folds: [CGRect], in size: CGSize) -> FoldPosture {
        guard let fold = folds.first(where: { divides($0, size) }) else { return .flat }
        return isAcross(fold) ? .laptop : .book
    }

    /// Insets that keep content of `size` off every active fold over it. A
    /// fold dividing the view leaves content on the side it belongs (`keep`),
    /// or the roomier side; one at an edge trims that edge.
    static func insets(clearingFolds folds: [CGRect], in size: CGSize, keep: FoldSide? = nil) -> EdgeInsets {
        let bounds = CGRect(origin: .zero, size: size)
        var insets = EdgeInsets()
        for fold in folds where overlaps(fold, bounds) {
            let side = divides(fold, size) ? keep : nil
            if isAcross(fold) {
                // Across: keep above or below it.
                let above = fold.minY, below = size.height - fold.maxY
                if side == .after || (side == nil && below >= above) {
                    insets.top = max(insets.top, fold.maxY)
                } else {
                    insets.bottom = max(insets.bottom, size.height - fold.minY)
                }
            } else {
                // Down: keep the leading or trailing page.
                let leading = fold.minX, trailing = size.width - fold.maxX
                if side == .after || (side == nil && trailing >= leading) {
                    insets.leading = max(insets.leading, fold.maxX)
                } else {
                    insets.trailing = max(insets.trailing, size.width - fold.minX)
                }
            }
        }
        return insets
    }

    /// Insets that keep text off hardware covering part of a view of `size`
    /// (`.occlusion` regions, like the outer display's camera): each one is
    /// cleared from whichever edge costs the least room.
    static func insets(clearingOcclusions occlusions: [CGRect], in size: CGSize) -> EdgeInsets {
        let bounds = CGRect(origin: .zero, size: size)
        var insets = EdgeInsets()
        for occlusion in occlusions {
            let overlap = occlusion.intersection(bounds)
            guard !overlap.isNull, overlap.width > 0, overlap.height > 0 else { continue }
            let options: [(Edge, CGFloat)] = [
                (.top, overlap.maxY),
                (.bottom, size.height - overlap.minY),
                (.leading, overlap.maxX),
                (.trailing, size.width - overlap.minX),
            ]
            guard let cheapest = options.min(by: { $0.1 < $1.1 }) else { continue }
            switch cheapest.0 {
            case .top: insets.top = max(insets.top, cheapest.1)
            case .bottom: insets.bottom = max(insets.bottom, cheapest.1)
            case .leading: insets.leading = max(insets.leading, cheapest.1)
            case .trailing: insets.trailing = max(insets.trailing, cheapest.1)
            }
        }
        return insets
    }

    /// A fold wider than tall runs across the view (laptop); else down it (book).
    private static func isAcross(_ fold: CGRect) -> Bool { fold.width >= fold.height }

    /// The fold overlaps the view by more than a sliver.
    private static func overlaps(_ fold: CGRect, _ bounds: CGRect) -> Bool {
        let overlap = fold.intersection(bounds)
        return !overlap.isNull && overlap.width > 1 && overlap.height > 1
    }

    /// The fold crosses the view and leaves a usable part on each side.
    private static func divides(_ fold: CGRect, _ size: CGSize) -> Bool {
        guard overlaps(fold, CGRect(origin: .zero, size: size)) else { return false }
        return isAcross(fold)
            ? fold.minY >= minimumPart && size.height - fold.maxY >= minimumPart
            : fold.minX >= minimumPart && size.width - fold.maxX >= minimumPart
    }
}

// MARK: - Reading the regions

extension FoldLayout {
    /// The frames of the active folds crossing or touching the proxy's view.
    static func activeFolds(in proxy: GeometryProxy) -> [CGRect] {
        if #available(iOS 27.1, *) {
            return proxy.reservedRegions(kind: .division).filter(\.isActive).map(\.frame)
        }
        return []
    }

    /// The frames of the active occlusions (camera, sensors) over the proxy's view.
    static func activeOcclusions(in proxy: GeometryProxy) -> [CGRect] {
        if #available(iOS 27.1, *) {
            return proxy.reservedRegions(kind: .occlusion).filter(\.isActive).map(\.frame)
        }
        return []
    }

    static func posture(of proxy: GeometryProxy) -> FoldPosture {
        posture(folds: activeFolds(in: proxy), in: proxy.size)
    }
}

// MARK: - Arrangement

/// A screen with two parts: `primary` is the part you touch (the flat bottom
/// half when folded like a laptop, the trailing page in a book fold);
/// `secondary` is what you look at (the upright top half, the leading page).
/// Closed or open, the primary lies over the secondary: a screen whose primary
/// is the whole screen shows the secondary only while folded; one whose primary
/// is controls over a camera (`showsSecondaryWhenFlat`) keeps it underneath.
/// Both builders get the posture, so a part can change with the fold.
struct FoldArrangement<Primary: View, Secondary: View>: View {
    private let showsSecondaryWhenFlat: Bool
    private let onPostureChange: ((FoldPosture) -> Void)?
    private let primary: (FoldPosture) -> Primary
    private let secondary: (FoldPosture) -> Secondary

    @State private var posture: FoldPosture = .flat

    init(showsSecondaryWhenFlat: Bool = false,
         onPostureChange: ((FoldPosture) -> Void)? = nil,
         @ViewBuilder primary: @escaping (FoldPosture) -> Primary,
         @ViewBuilder secondary: @escaping (FoldPosture) -> Secondary) {
        self.showsSecondaryWhenFlat = showsSecondaryWhenFlat
        self.onPostureChange = onPostureChange
        self.primary = primary
        self.secondary = secondary
    }

    var body: some View {
        Group {
            if #available(iOS 27.1, *) {
                // Overlay, on both axes: a laptop fold stacks the parts (the
                // primary on the flat bottom half), a book fold puts them side
                // by side, and nothing sits on the crease either way.
                ArrangementView {
                    primary(posture)
                        .keepingClearOfFolds(keep: .after)
                } secondary: {
                    // Otherwise the primary covers it when flat: leave it out,
                    // so VoiceOver doesn't find a hidden copy behind the screen.
                    if posture.isFolded || showsSecondaryWhenFlat {
                        secondary(posture)
                            .keepingClearOfFolds(keep: .before)
                    }
                }
                .arrangementViewStyle(.overlay)
            } else if showsSecondaryWhenFlat {
                ZStack {
                    secondary(.flat)
                    primary(.flat)
                }
            } else {
                primary(.flat)
            }
        }
        .onGeometryChange(for: FoldPosture.self) { proxy in
            FoldLayout.posture(of: proxy)
        } action: { newValue in
            posture = newValue
            onPostureChange?(newValue)
        }
    }
}

// MARK: - Clearances

private struct FoldClearance: ViewModifier {
    let keep: FoldSide?
    @State private var insets = EdgeInsets()

    func body(content: Content) -> some View {
        content
            .padding(insets)
            .fillingProposal()
            // Measured outside the padding, on the space offered rather than
            // the content, so the padding never feeds back.
            .onGeometryChange(for: EdgeInsets.self) { proxy in
                FoldLayout.insets(clearingFolds: FoldLayout.activeFolds(in: proxy), in: proxy.size, keep: keep)
            } action: { newValue in
                insets = newValue
            }
    }
}

private struct OcclusionClearance: ViewModifier {
    @State private var insets = EdgeInsets()

    func body(content: Content) -> some View {
        content
            .padding(insets)
            .fillingProposal()
            .onGeometryChange(for: EdgeInsets.self) { proxy in
                FoldLayout.insets(clearingOcclusions: FoldLayout.activeOcclusions(in: proxy), in: proxy.size)
            } action: { newValue in
                insets = newValue
            }
    }
}

private extension View {
    /// Exactly the space offered, whatever the content's size: content taller
    /// than its half (a form on a short top half) overflows inside this frame
    /// rather than growing it into the fold, where its padding would grow it
    /// again, and narrower content is centred, as at the root of a navigation
    /// stack, rather than pushed to the leading edge.
    func fillingProposal() -> some View {
        frame(minWidth: 0, maxWidth: .infinity, minHeight: 0, maxHeight: .infinity)
    }
}

extension View {
    /// Keeps this view's content off an active fold crossing it, on the side
    /// it belongs (or the roomier one). No change when nothing is folded.
    func keepingClearOfFolds(keep: FoldSide? = nil) -> some View {
        modifier(FoldClearance(keep: keep))
    }

    /// Keeps this view's content (text, controls) off hardware covering the
    /// display, like the outer display's camera, for views that draw outside
    /// the safe area. No change elsewhere.
    func keepingClearOfOcclusions() -> some View {
        modifier(OcclusionClearance())
    }
}

//
//  ViewsComponentsVerticalBars.swift
//  Clearlist
//
//  Bars down the side. On iPhone Duo (iOS 27.1) the system can stand its bars
//  vertically on the leading or trailing edge: always on the outer display,
//  and beside the open list on the inner one. That strip holds the status bar
//  and the back button, and takes toolbar items that are an icon and a title;
//  a word alone, or an item drawn as a custom view, stays in a bar across the
//  top.
//

import SwiftUI

// MARK: - Which edge

extension EnvironmentValues {
    /// The edge the system's bars stand on for this view (`toolbarVerticalEdge`,
    /// iOS 27.1), nil where they run across the top and bottom, as on every
    /// iPhone before the Duo.
    var verticalBarEdge: HorizontalEdge? {
        if #available(iOS 27.1, macOS 27.1, *) {
            toolbarVerticalEdge
        } else {
            nil
        }
    }
}

// MARK: - Toolbar items a side bar can show

/// A bar's word button (Cancel, Done, Save…). Where the bar runs across the
/// top it is the word alone, exactly the button it always was; where the bar
/// stands down the side, which only shows items with an icon, it is the word
/// with its icon.
struct BarButton: View {
    private let title: LocalizedStringKey
    private let systemImage: String
    private let action: () -> Void
    @Environment(\.verticalBarEdge) private var verticalBarEdge

    init(_ title: LocalizedStringKey, systemImage: String, action: @escaping () -> Void) {
        self.title = title
        self.systemImage = systemImage
        self.action = action
    }

    var body: some View {
        if verticalBarEdge == nil {
            Button(title, action: action)
        } else {
            Button(title, systemImage: systemImage, action: action)
        }
    }
}

/// A toolbar icon button's face. From iOS 27 it is an icon with a title, which
/// a bar standing down the side needs (it shows only items with both) and a
/// bar across the top draws as the icon; on iOS 26 the bare icon, drawn exactly
/// as before.
struct BarIcon: View {
    private let title: LocalizedStringKey
    private let systemImage: String

    init(_ title: LocalizedStringKey, systemImage: String) {
        self.title = title
        self.systemImage = systemImage
    }

    var body: some View {
        if #available(iOS 27.0, macOS 27.0, *) {
            Label(title, systemImage: systemImage)
        } else {
            Image(systemName: systemImage)
        }
    }
}

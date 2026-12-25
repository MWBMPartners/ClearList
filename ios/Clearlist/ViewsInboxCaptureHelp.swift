//
//  ViewsInboxCaptureHelp.swift
//  Clearlist
//
//  Help for the ways to save something to the Smart Inbox without opening ClearList (S2-14; BRIEF 1). The steps are the
//  ones iOS offers; the wording says plainly that some options depend on the iPhone model and the iOS version, and that
//  no single gesture works everywhere. ClearList doesn't set any of these up for you.
//
//  Identifiers: `inbox-settings-shortcuts-link`, `inbox-settings-shortcuts-help`.
//

import SwiftUI

struct InboxCaptureHelpLink: View {
    var body: some View {
        NavigationLink {
            Pushed { InboxCaptureHelpView() }
        } label: {
            Label("Capture Shortcuts", systemImage: "bolt.horizontal")
        }
        .accessibilityIdentifier("inbox-settings-shortcuts-link")
    }
}

struct InboxCaptureHelpView: View {
    struct Topic: Identifiable, Equatable {
        let id: String
        let title: String
        let note: String
        let steps: [String]
    }

    /// Always works, and the base for the rest.
    static let intro = "The quickest way to save something is the Share button. Choose Save to ClearList in the share sheet. The options below save without opening ClearList, and which of them you have depends on your iPhone and your iOS version. You set each one up yourself in iOS."

    static let topics: [Topic] = [
        Topic(id: "action-button", title: "Action Button",
              note: "On iPhone models with an Action Button (iPhone 15 Pro and later, and every iPhone 16).",
              steps: ["Open Settings, then Action Button.",
                      "Swipe to Shortcut and tap Choose a Shortcut.",
                      "Pick a shortcut that uses Save to ClearList. To make one, see Siri and Shortcuts below."]),
        Topic(id: "back-tap", title: "Back Tap",
              note: "On iPhone 8 and later.",
              steps: ["Open Settings, then Accessibility, then Touch, then Back Tap.",
                      "Choose Double Tap or Triple Tap, then pick your Save to ClearList shortcut.",
                      "Back Tap can be unreliable in a thick case."]),
        Topic(id: "siri", title: "Siri and Shortcuts",
              note: "On every iPhone that runs ClearList.",
              steps: ["Open the Shortcuts app and tap New Shortcut.",
                      "Add the Save to ClearList action from ClearList, and choose what it saves.",
                      "Name the shortcut. Say Hey Siri, then its name, to run it."]),
        Topic(id: "lock-screen", title: "Lock Screen and Control Center",
              note: "Needs iOS 18 or later.",
              steps: ["Touch and hold an empty part of Control Center, then tap Add a Control and choose your Save to ClearList shortcut.",
                      "For the Lock Screen, touch and hold it, tap Customise, then tap a control at the bottom to swap it.",
                      "Some controls ask you to unlock your iPhone first."]),
        Topic(id: "safari", title: "Safari Extension",
              note: "Saves the page you're on. It only reads the page when you tap it.",
              steps: ["Open Settings, then Apps, then Safari, then Extensions. On iOS 17 and earlier, open Settings, then Safari, then Extensions.",
                      "Turn on ClearList.",
                      "In Safari, tap the page menu (the aA or puzzle-piece button), choose ClearList, then tap Save."]),
    ]

    static let footer = "ClearList can't set these up for you, and none of them works in every app or on every iPhone. If a step looks different on your iPhone, search Settings for the name."

    var body: some View {
        List {
            Section {
                Text(Self.intro)
                    .appFont(size: 15)
                    .accessibilityIdentifier("inbox-settings-shortcuts-help")
            }
            .styledRow()
            ForEach(Self.topics) { topic in
                Section {
                    Text(topic.note)
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                    ForEach(Array(topic.steps.enumerated()), id: \.offset) { index, step in
                        Text("\(index + 1). \(step)").appFont(size: 15)
                    }
                } header: {
                    StyleSectionTitle(title: topic.title)
                }
                .styledRow()
                .accessibilityIdentifier("inbox-settings-shortcuts-\(topic.id)")
            }
            Section {} footer: { Text(Self.footer).sectionNote() }
        }
        .styledList()
        .navigationTitle("Capture Shortcuts")
        .navigationBarTitleDisplayMode(.inline)
    }
}

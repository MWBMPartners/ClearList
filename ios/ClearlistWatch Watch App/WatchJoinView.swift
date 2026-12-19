//
//  WatchJoinView.swift
//  ClearlistWatch
//
//  "Join with a Code" (docs/widgets/DESIGN.md §8.6, W37): the ten-symbol code a parent made with "Code for a Watch" on
//  their phone. The server's own switch for it is off until the owner decides (§13); `WatchJoinCode` says so quietly.
//

import SwiftUI

struct WatchJoinView: View {
    @EnvironmentObject var standalone: WatchStandaloneController
    @State private var code = ""
    @State private var message: String?
    @State private var isJoining = false

    var body: some View {
        List {
            // OWNER REVIEW: the words.
            TextField("Code", text: $code)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                .accessibilityIdentifier("watch-join-code")
                .onChange(of: code) { _, typed in
                    let shown = WatchJoinCode.display(typed)
                    if shown != typed, typed.filter({ !$0.isWhitespace && $0 != "-" }).count <= 10 { code = shown }
                }
            Button("Join") { join() }
                .disabled(!WatchJoinCode.isWellFormed(code) || isJoining)
                .accessibilityIdentifier("watch-join-button")
            if let message {
                Text(message).font(.footnote).foregroundStyle(.secondary)
                    .accessibilityIdentifier("watch-join-message")
            }
        }
        .navigationTitle("Join with a Code")
    }

    private func join() {
        isJoining = true
        let typed = code
        Task {
            let outcome = await standalone.join(code: typed)
            isJoining = false
            message = outcome.message
            if case .joined = outcome { code = "" }
        }
    }
}

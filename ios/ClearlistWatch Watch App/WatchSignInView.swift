//
//  WatchSignInView.swift
//  ClearlistWatch
//
//  Shown on a Family Setup Watch with no phone and no session (docs/widgets/DESIGN.md §8.6): Sign in with Apple, with the
//  SHA-256 nonce the token exchange needs (API_CONTRACT §1.1). Nothing here is reachable while standalone mode is off.
//

import SwiftUI
import AuthenticationServices

struct WatchSignInView: View {
    @EnvironmentObject var standalone: WatchStandaloneController
    @State private var nonce = WatchStandaloneController.makeNonce()

    var body: some View {
        VStack(spacing: 10) {
            Text("ClearList").font(.headline)
            // OWNER REVIEW: the words.
            Text("Sign in to see your lists on this watch.")
                .font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary)
            SignInWithAppleButton(.signIn) { request in
                nonce = WatchStandaloneController.makeNonce()
                request.requestedScopes = [.fullName, .email]
                request.nonce = nonce.hashed
            } onCompletion: { result in
                let raw = nonce.raw
                Task { await standalone.signIn(with: result, rawNonce: raw) }
            }
            .accessibilityIdentifier("watch-sign-in")
            if let notice = standalone.notice {
                Text(notice).font(.caption2).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
        }
        .padding(.horizontal, 6)
    }
}

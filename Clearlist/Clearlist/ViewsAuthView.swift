//
//  ViewsAuthView.swift
//  Clearlist
//
//  Sign-in screen shown when no Supabase session exists.
//
//  FLOW
//  ────
//  1. User taps "Sign in with Apple".
//  2. We generate a random nonce and SHA-256 hash it.
//  3. The *hashed* nonce is sent to Apple as the request nonce so Apple embeds
//     sha256(rawNonce) inside the JWT it returns.
//  4. We forward the Apple identity token + the *raw* nonce to Supabase's OIDC
//     endpoint (/auth/v1/token?grant_type=id_token).
//  5. Supabase re-hashes our raw nonce and compares to Apple's JWT claim —
//     this proves the request wasn't replayed by an attacker.
//  6. On success, SupabaseManager persists the session to Keychain and sets
//     isAuthenticated = true, causing ClearlistApp to swap to ContentView.
//
//  SKIP AUTH
//  ─────────
//  A "Continue without signing in" button sets @AppStorage clearlist.skippedAuth
//  to true so ClearlistApp shows ContentView anyway. The receipt scanner and
//  cloud sync won't work without auth, but the local-first app functions fully.
//
//  NOTES
//  ─────
//  • AuthenticationServices + CryptoKit are available on iOS 14+ / macOS 11+.
//  • No #if canImport(UIKit) needed — SignInWithAppleButton is multiplatform.
//  • Never import UIKit here per project rules.
//

import SwiftUI
import Combine
import AuthenticationServices
import CryptoKit

struct AuthView: View {

    /// When true, ClearlistApp shows ContentView even without a Supabase session.
    @AppStorage("clearlist.skippedAuth") private var hasSkippedAuth = false

    @ObservedObject private var supabase = SupabaseManager.shared

    @State private var currentNonce: String?
    @State private var isLoading = false
    @State private var errorMessage: String?

    var body: some View {
        ZStack {
            Color.systemGroupedBackground
                .ignoresSafeArea()

            VStack(spacing: 0) {

                Spacer()

                // ── Branding ─────────────────────────────────────────────────
                VStack(spacing: 16) {
                    Text("🛒")
                        .font(.system(size: 80))

                    Text("ClearList")
                        .font(.system(size: 38, weight: .bold, design: .rounded))

                    Text("Your smart shopping companion")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .padding(.bottom, 56)

                // ── Feature highlights ────────────────────────────────────────
                VStack(spacing: 14) {
                    FeatureRow(icon: "wand.and.sparkles", text: "AI receipt scanning — 30 free scans a day")
                    FeatureRow(icon: "arrow.triangle.2.circlepath", text: "Sync lists across all your devices")
                    FeatureRow(icon: "chart.bar.fill",             text: "Spending analytics and price tracking")
                    FeatureRow(icon: "person.2.fill",              text: "Share lists with household members")
                }
                .padding(.horizontal, 32)
                .padding(.bottom, 48)

                // ── Sign in ───────────────────────────────────────────────────
                VStack(spacing: 16) {
                    if isLoading {
                        ProgressView()
                            .frame(height: 52)
                    } else {
                        SignInWithAppleButton(.signIn) { request in
                            let nonce = randomNonceString()
                            currentNonce = nonce
                            request.requestedScopes = [.fullName, .email]
                            request.nonce = sha256Hash(nonce)
                        } onCompletion: { result in
                            handleCompletion(result)
                        }
#if canImport(UIKit)
                        .signInWithAppleButtonStyle(.black)
#endif
                        .frame(height: 52)
                        .cornerRadius(12)
                        .padding(.horizontal, 32)
                    }

                    if let error = errorMessage {
                        Text(error)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 32)
                    }
                }

                Spacer()

                // ── Skip ──────────────────────────────────────────────────────
                Button {
                    hasSkippedAuth = true
                } label: {
                    Text("Continue without signing in")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .padding(.bottom, 32)
            }
        }
    }

    // MARK: - Apple Sign-In handler

    private func handleCompletion(_ result: Result<ASAuthorization, Error>) {
        switch result {
        case .success(let auth):
            guard
                let credential = auth.credential as? ASAuthorizationAppleIDCredential,
                let tokenData  = credential.identityToken,
                let idToken    = String(data: tokenData, encoding: .utf8),
                let nonce      = currentNonce
            else {
                errorMessage = "Apple sign-in returned incomplete credentials."
                return
            }

            isLoading    = true
            errorMessage = nil

            Task {
                do {
                    try await supabase.signInWithApple(
                        identityToken: idToken,
                        rawNonce:      nonce,
                        fullName:      credential.fullName
                    )
                    // SupabaseManager.session is now set → ClearlistApp swaps view automatically
                } catch {
                    await MainActor.run {
                        errorMessage = error.localizedDescription
                        isLoading    = false
                    }
                }
            }

        case .failure(let error):
            // User cancelled (ASAuthorizationError.canceled) — no need to show an error.
            let asError = error as? ASAuthorizationError
            if asError?.code != .canceled {
                errorMessage = error.localizedDescription
            }
        }
    }

    // MARK: - Nonce helpers
    //
    // Apple requires a nonce to prevent replay attacks. The pattern is:
    //   rawNonce   → kept in memory, sent to Supabase
    //   sha256(raw) → sent to Apple so it embeds it in the JWT
    //
    // This is the implementation recommended in Apple's Sign in with Apple docs
    // and adapted for Swift 5.9 / CryptoKit.

    private func randomNonceString(length: Int = 32) -> String {
        precondition(length > 0)
        let charset: [Character] =
            Array("0123456789ABCDEFGHIJKLMNOPQRSTUVXYZabcdefghijklmnopqrstuvwxyz-._")
        var result = ""
        var remainingLength = length

        while remainingLength > 0 {
            let randoms: [UInt8] = (0 ..< 16).map { _ in
                var random: UInt8 = 0
                let errorCode = SecRandomCopyBytes(kSecRandomDefault, 1, &random)
                if errorCode != errSecSuccess {
                    fatalError("Unable to generate nonce. SecRandomCopyBytes failed with OSStatus \(errorCode).")
                }
                return random
            }

            randoms.forEach { random in
                if remainingLength == 0 { return }
                if random < charset.count {
                    result.append(charset[Int(random)])
                    remainingLength -= 1
                }
            }
        }
        return result
    }

    private func sha256Hash(_ input: String) -> String {
        let inputData  = Data(input.utf8)
        let hashedData = SHA256.hash(data: inputData)
        return hashedData.compactMap { String(format: "%02x", $0) }.joined()
    }
}

// MARK: - Feature Row

private struct FeatureRow: View {
    let icon: String
    let text: String

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(.blue)
                .frame(width: 28)

            Text(text)
                .font(.subheadline)
                .foregroundStyle(.primary)

            Spacer()
        }
    }
}

// MARK: - Preview

#Preview {
    AuthView()
}

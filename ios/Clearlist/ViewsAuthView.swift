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
//  On ClearlistApp's full-screen gate, "Continue Without Signing In" sets
//  @AppStorage clearlist.skippedAuth to true so ClearlistApp shows ContentView
//  anyway. The receipt scanner and cloud sync won't work without auth, but the
//  local-first app functions fully. Presented as a sheet, the view offers
//  Cancel instead.
//
//  NOTES
//  ─────
//  • AuthenticationServices + CryptoKit are available on iOS 14+ / macOS 11+.
//  • No #if canImport(UIKit) needed — SignInWithAppleButton is multiplatform.
//  • Never import UIKit here per project rules.
//

import SwiftUI
import AuthenticationServices
import CryptoKit
import Security

/// Sign in with Apple nonce, for both sign-in and account-deletion proof:
/// the raw value goes to Supabase, its SHA-256 to Apple.
enum AppleAuthorizationNonce {
    /// 32 random bytes as lowercase hex; throws rather than crashing if the system RNG fails.
    nonisolated static func make() throws -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            throw SupabaseError.encodingFailed
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
    nonisolated static func hash(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

struct AuthView: View {
    /// ClearlistApp's full-screen gate, which offers local-only use; otherwise a sheet with Cancel.
    var isAppGate = false
    /// Signing in rebuilds the view tree on Home; this list is reopened afterwards.
    var returnToListID: UUID?

    /// When true, ClearlistApp shows ContentView even without a Supabase session.
    @AppStorage("clearlist.skippedAuth") private var hasSkippedAuth = false

    @ObservedObject private var supabase = SupabaseManager.shared

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    @State private var currentNonce: String?
    @State private var isLoading = false
    @State private var errorMessage: String?

    var body: some View {
        if isAppGate {
            content
        } else {
            NavigationStack {
                content
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { dismiss() }
                                .disabled(isLoading)
                        }
                    }
            }
        }
    }

    private var content: some View {
        GeometryReader { geometry in
            ScrollView {
                VStack(spacing: 32) {
                    VStack(spacing: 14) {
                        // Brand app-mark: cart glyph on the signature gradient.
                        ZStack {
                            RoundedRectangle(cornerRadius: 26, style: .continuous)
                                .fill(Theme.current.accentFill)
                                .frame(width: 100, height: 100)
                            Image(systemName: "cart.fill")
                                .font(.app(size: 46, weight: .semibold))
                                .foregroundStyle(Theme.current.onAccentFill)
                        }
                        .accessibilityHidden(true)

                        Text("ClearList")
                            .font(.app(.largeTitle, weight: .bold, design: .rounded))
                            .accessibilityAddTraits(.isHeader)

                        Text("Your smart shopping companion")
                            .font(.app(.subheadline))
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }

                    VStack(spacing: 18) {
                        FeatureRow(icon: "wand.and.sparkles", text: "AI receipt scanning — \(ScanBalance.defaultPerMonth) free scans a month")
                        FeatureRow(icon: "arrow.triangle.2.circlepath", text: "Sync lists across all your devices")
                        FeatureRow(icon: "chart.bar.fill", text: "Spending analytics and price tracking")
                        FeatureRow(icon: "person.2.fill", text: "Share lists with household members")
                    }

                    VStack(spacing: 12) {
                        if isLoading {
                            ProgressView("Signing in…")
                                .frame(minHeight: 52)
                                .onAppear { AccessibilityNotification.Announcement("Signing in").post() }
                        } else {
                            SignInWithAppleButton(.signIn) { request in
                                errorMessage = nil
                                // On RNG failure the nonce stays nil and completion reports it.
                                currentNonce = try? AppleAuthorizationNonce.make()
                                request.requestedScopes = [.fullName, .email]
                                request.nonce = currentNonce.map(AppleAuthorizationNonce.hash)
                            } onCompletion: { result in
                                handleCompletion(result)
                            }
                            .signInWithAppleButtonStyle(colorScheme == .dark ? .white : .black)
                            // Built once by UIKit: rebuild it when light/dark changes after launch.
                            .id(colorScheme)
                            .frame(height: 52)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }

                        if let error = errorMessage {
                            Text(error)
                                .font(.app(.callout))
                                .foregroundStyle(Color.warningText)
                                .multilineTextAlignment(.center)
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("sign-in-error")
                                // The failure appears under the button; say it aloud, since focus stays where it was.
                                .onAppear { AccessibilityNotification.Announcement(error).post() }
                                .onChange(of: error) { _, new in AccessibilityNotification.Announcement(new).post() }
                        }

                        if isAppGate {
                            Button {
                                hasSkippedAuth = true
                            } label: {
                                Text("Continue Without Signing In")
                                    .font(.app(.subheadline, weight: .medium))
                                    .multilineTextAlignment(.center)
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .foregroundStyle(.secondary)
                        }
                    }
                }
                .frame(maxWidth: 440)
                .padding(.horizontal, 28)
                .padding(.vertical, 32)
                .frame(maxWidth: .infinity, minHeight: geometry.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(Theme.current.canvas.ignoresSafeArea())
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
                    // SupabaseManager.session is now set → ClearlistApp swaps view automatically.
                    // The account transition clears openListID, so request the list only now.
                    if let returnToListID {
                        UserDefaults.standard.set(returnToListID.uuidString, forKey: "clearlist.openListID")
                    }
                } catch {
                    await MainActor.run {
                        errorMessage = ErrorText.message(for: error)
                        isLoading    = false
                    }
                }
            }

        case .failure(let error):
            // User cancelled (ASAuthorizationError.canceled) — no need to show an error.
            let asError = error as? ASAuthorizationError
            if asError?.code != .canceled {
                errorMessage = ErrorText.message(for: error)
            }
        }
    }
}

// MARK: - Feature Row

private struct FeatureRow: View {
    let icon: String
    let text: String

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon)
                .font(.app(.body, weight: .medium))
                .foregroundStyle(AppTheme.brand)
                .frame(width: 28)
                .accessibilityHidden(true)

            Text(text)
                .font(.app(.subheadline))
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

// MARK: - Preview

#Preview {
    AuthView(isAppGate: true)
}

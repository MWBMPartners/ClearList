import SwiftUI
import AuthenticationServices

struct DeleteAccountView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var colorScheme
    @ObservedObject private var manager = SupabaseManager.shared
    @State private var nonce: String?
    @State private var isDeleting = false
    @State private var errorMessage: String?
    private let lease = SupabaseManager.shared.accountLease

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Image(systemName: "person.crop.circle.badge.minus")
                    .appFont(size: 48).foregroundStyle(.red)
                Text("Confirm Your Apple ID")
                    .font(.app(.title2, weight: .bold))
                Text("Continue with the Apple ID linked to this ClearList account to permanently delete your account, cloud backups, and lists only you use. Lists and trips you share pass to the next person on them. Your memberships in other lists will be removed. Personal lists, receipts, and history stored on this device and in iCloud will remain.")
                    .font(.app(.body)).foregroundStyle(.secondary)
                if isDeleting {
                    ProgressView("Deleting account…")
                } else if manager.hasPendingAccountDeletion {
                    Button("Retry Account Deletion") {
                        isDeleting = true
                        errorMessage = nil
                        Task {
                            do {
                                try manager.validate(lease)
                                try await manager.retryAccountDeletion()
                                dismiss()
                            } catch {
                                isDeleting = false
                                errorMessage = ErrorText.message(for: error)
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    Text("Deletion has started. This retries the saved request without signing in again. You can keep using personal data while the request is pending.")
                        .font(.app(.callout)).foregroundStyle(.secondary)
                } else {
                    SignInWithAppleButton(.continue) { request in
                        do {
                            try SupabaseManager.shared.validate(lease)
                            let fresh = try AppleAuthorizationNonce.make()
                            nonce = fresh
                            request.nonce = AppleAuthorizationNonce.hash(fresh)
                            request.requestedScopes = []
                        } catch { errorMessage = ErrorText.message(for: error) }
                    } onCompletion: { result in complete(result) }
                    .signInWithAppleButtonStyle(colorScheme == .dark ? .white : .black)
                    // Built once by UIKit: rebuild it when light/dark changes after launch.
                    .id(colorScheme)
                    .frame(height: 50)
                    .accessibilityIdentifier("confirm-account-deletion-apple")
                }
                if let errorMessage {
                    Text(errorMessage).foregroundStyle(Color.warningText).font(.app(.callout))
                        .accessibilityIdentifier("delete-account-error")
                        .onAppear { AccessibilityNotification.Announcement(errorMessage).post() }
                        .onChange(of: errorMessage) { _, new in AccessibilityNotification.Announcement(new).post() }
                }
            }
            .multilineTextAlignment(.center)
            .padding(24)
            .navigationTitle("Delete Account")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(isDeleting)
                }
            }
        }
        .interactiveDismissDisabled(isDeleting)
    }

    private func complete(_ result: Result<ASAuthorization, Error>) {
        do {
            let authorization = try result.get()
            guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
                  let codeData = credential.authorizationCode,
                  let code = String(data: codeData, encoding: .utf8),
                  let tokenData = credential.identityToken,
                  let token = String(data: tokenData, encoding: .utf8),
                  let nonce else { throw SupabaseError.encodingFailed }
            self.nonce = nil
            isDeleting = true
            errorMessage = nil
            Task {
                do {
                    try SupabaseManager.shared.validate(lease)
                    try await SupabaseManager.shared.deleteAccount(
                        authorizationCode: code, identityToken: token, nonce: nonce
                    )
                    dismiss()
                } catch {
                    isDeleting = false
                    errorMessage = "Deletion couldn't be completed. Your personal device and iCloud data is preserved. \(ErrorText.message(for: error))"
                }
            }
        } catch {
            if (error as? ASAuthorizationError)?.code != .canceled {
                errorMessage = ErrorText.message(for: error)
            }
        }
    }
}

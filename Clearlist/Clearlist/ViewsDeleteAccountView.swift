import SwiftUI
import AuthenticationServices
import CryptoKit
import Security

/// Generates a fresh proof for either sign-in or irreversible account deletion.
enum AppleAuthorizationNonce {
    static func make() throws -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            throw SupabaseError.encodingFailed
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
    static func hash(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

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
                    .font(.system(size: 48)).foregroundStyle(.red)
                Text("Confirm your Apple ID")
                    .font(.title2.bold())
                Text("Continue with the Apple ID linked to this Clearlist account to permanently delete your account, cloud backups, and lists you own in collaboration. Your memberships in other lists will be removed. Personal lists, receipts, and history stored on this device and in iCloud will remain.")
                    .font(.body).foregroundStyle(.secondary)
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
                                errorMessage = error.localizedDescription
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    Text("Deletion has started. This retries the saved request without signing in again. You can keep using personal data while the request is pending.")
                        .font(.callout).foregroundStyle(.secondary)
                } else {
                    SignInWithAppleButton(.continue) { request in
                        do {
                            try SupabaseManager.shared.validate(lease)
                            let fresh = try AppleAuthorizationNonce.make()
                            nonce = fresh
                            request.nonce = AppleAuthorizationNonce.hash(fresh)
                            request.requestedScopes = []
                        } catch { errorMessage = error.localizedDescription }
                    } onCompletion: { result in complete(result) }
                    .signInWithAppleButtonStyle(colorScheme == .dark ? .white : .black)
                    .frame(height: 50)
                    .accessibilityIdentifier("confirm-account-deletion-apple")
                }
                if let errorMessage {
                    Text(errorMessage).foregroundStyle(.red).font(.callout)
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
                    errorMessage = "Deletion could not be completed. Your personal device and iCloud data is preserved. \(error.localizedDescription)"
                }
            }
        } catch {
            if (error as? ASAuthorizationError)?.code != .canceled {
                errorMessage = error.localizedDescription
            }
        }
    }
}

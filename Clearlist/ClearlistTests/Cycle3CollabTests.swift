import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct SupabaseErrorMessageTests {
    private let friendly = "Account deletion is in progress, so this account can't do that. Your personal data remains available."

    /// parse-receipt and the guarded RPCs answer 403 "Account unavailable" once deletion starts.
    @Test func accountUnavailableReadsAsPlainLanguage() {
        let error: Error = SupabaseError.httpError(statusCode: 403, message: "Account unavailable")
        #expect(error.localizedDescription == friendly)
        #expect(!error.localizedDescription.contains("Supabase error"))
    }

    @Test func otherFailuresKeepTheirStatusAndServerMessage() {
        #expect(SupabaseError.httpError(statusCode: 403, message: "This shared list is no longer editable.").errorDescription
                == "Supabase error 403: This shared list is no longer editable.")
        #expect(SupabaseError.httpError(statusCode: 500, message: "Account unavailable").errorDescription
                == "Supabase error 500: Account unavailable")
    }

    /// The app's own account-lifecycle refusals read as written; server 409s keep their context.
    @Test func lifecycleRefusalsShowTheirGuidanceButServerConflictsKeepContext() {
        let guidance = "Account deletion is in progress. Open Settings to retry deletion."
        #expect(SupabaseError.accountLifecycle(guidance).errorDescription == guidance)
        #expect(SupabaseError.httpError(statusCode: 409, message: "duplicate key value").errorDescription
                == "Supabase error 409: duplicate key value")
    }
}

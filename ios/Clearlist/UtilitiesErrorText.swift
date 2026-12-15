//
//  UtilitiesErrorText.swift
//  Clearlist
//
//  What a person is told when something fails (house style; readability audit M10). The app's
//  own errors are written for people, so they're shown as they are; anything else (a dropped
//  connection, a system or decoding error) is one plain sentence, and its raw text goes to the
//  log only. Android: `ErrorText.kt` (core/network).
//

import Foundation
import os

enum ErrorText {
    /// What's shown for an error that wasn't written for people.
    static let connection = "Check your connection and try again."
    /// The plain sentence for a failure on this device, where the connection isn't the cause.
    static let tryAgain = "Try again."

    private static let log = Logger(subsystem: "com.mwbm.Clearlist", category: "Errors")

    /// `error` in the app's own words when it has them (its `LocalizedError`s), else `fallback`,
    /// with the raw error logged.
    static func message(for error: Error, otherwise fallback: String = connection) -> String {
        if let text = ownText(error) { return text }
        log.error("Shown as \"\(fallback, privacy: .public)\": \(String(describing: error))")
        return fallback
    }

    /// The app's own wording for `error`, or nil for a system, transport or decoding error (and for
    /// a server reply that couldn't be read, whose description is the decoder's).
    static func ownText(_ error: Error) -> String? {
        if case SupabaseError.decodingFailed = error { return nil }
        guard let text = (error as? LocalizedError)?.errorDescription,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return text
    }
}

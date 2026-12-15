//
//  ErrorTextTests.swift
//  ClearlistTests
//
//  What a failure says (readability audit M10): the app's own errors in their words, anything
//  else (a dropped connection, a system or decoding error) in one plain sentence, never the
//  system's text. Android: ErrorTextTest.kt.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ErrorTextTests {
    private struct Blank: LocalizedError {
        var errorDescription: String? { "  " }
    }

    @Test func theAppsOwnErrorsKeepTheirWords() {
        #expect(ErrorText.message(for: SupabaseError.invalidInput("That name is too long.")) == "That name is too long.")
        #expect(ErrorText.message(for: SupabaseError.rateLimited("Too many tries. Wait a minute.")) == "Too many tries. Wait a minute.")
        #expect(ErrorText.message(for: SupabaseError.httpError(statusCode: 403, message: SupabaseError.accountUnavailable))
            == SupabaseError.accountUnavailableMessage)
        #expect(ErrorText.message(for: SupabaseError.invalidInput("That name is too long."), otherwise: ErrorText.tryAgain)
            == "That name is too long.")
    }

    @Test func aDroppedConnectionIsOnePlainSentence() {
        #expect(ErrorText.connection == "Check your connection and try again.")
        #expect(ErrorText.message(for: URLError(.notConnectedToInternet)) == ErrorText.connection)
        #expect(ErrorText.message(for: URLError(.timedOut)) == ErrorText.connection)
        #expect(ErrorText.message(for: NSError(domain: NSURLErrorDomain, code: NSURLErrorCannotFindHost)) == ErrorText.connection)
    }

    @Test func systemAndDecodingErrorsNeverShowTheirText() {
        #expect(ErrorText.message(for: NSError(domain: "Raw", code: 1, userInfo: [NSLocalizedDescriptionKey: "Raw text"]))
            == ErrorText.connection)
        #expect(ErrorText.message(for: DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "bad")))
            == ErrorText.connection)
        #expect(ErrorText.message(for: SupabaseError.decodingFailed("The data couldn't be read.")) == ErrorText.connection)
        #expect(ErrorText.message(for: Blank()) == ErrorText.connection)
    }

    @Test func aFailureOnThisDeviceSaysTryAgain() {
        #expect(ErrorText.tryAgain == "Try again.")
        #expect(ErrorText.message(for: CocoaError(.fileWriteOutOfSpace), otherwise: ErrorText.tryAgain) == "Try again.")
        #expect(ErrorText.message(for: SupabaseError.decodingFailed("x"), otherwise: ErrorText.tryAgain) == "Try again.")
    }
}

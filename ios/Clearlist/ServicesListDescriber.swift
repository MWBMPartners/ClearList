//
//  ServicesListDescriber.swift
//  Clearlist
//
//  Apple's on-device model, asked what one list is for (ClearList V2 A12). The list goes to the model on this phone and nowhere
//  else; nothing of it or of the answer is logged. Whether the model is there is asked every time, since Apple Intelligence can be
//  turned on or off, or be downloading. `ListAboutReader` decides when, and `ListDescription` what is kept.
//

import Foundation
import FoundationModels

nonisolated enum PhoneModelState: Equatable, Sendable {
    case ready
    /// Apple Intelligence is on and still downloading.
    case preparing
    /// This phone could, once the person turns Apple Intelligence on.
    case switchedOff
    /// Not this phone, or not this language.
    case unsupported
}

/// The model was busy, or the system took it away. It says nothing of the list, so the list may be tried another time.
nonisolated struct ListDescriberBusy: Error {}

nonisolated protocol ListDescribing: Sendable {
    func state(_ locale: Locale) -> PhoneModelState
    /// What the model said, unchecked. Throws `ListDescriberBusy`, or anything else for a refusal or an answer it couldn't give.
    func describe(_ list: ListToDescribe, locale: Locale) async throws -> (line: String, words: [String])
}

@Generable(description: "What a person's list is for, in general words")
nonisolated struct GeneratedListDescription {
    @Guide(description: "One short general sentence saying what kind of thing the list holds. Empty if unclear.")
    var line: String
    @Guide(description: "Short everyday names for what the list is for, the likeliest first. Lower case.", .maximumCount(ListDescription.maxWords))
    var belongs: [String]
}

nonisolated struct PhoneListDescriber: ListDescribing {
    func state(_ locale: Locale) -> PhoneModelState {
        let model = SystemLanguageModel.default
        guard model.supportsLocale(locale) else { return .unsupported }
        switch model.availability {
        case .available: return .ready
        case .unavailable(.appleIntelligenceNotEnabled): return .switchedOff
        case .unavailable(.modelNotReady): return .preparing
        case .unavailable: return .unsupported
        }
    }

    /// A session of its own for each list, so none is in another's context.
    @concurrent
    func describe(_ list: ListToDescribe, locale: Locale) async throws -> (line: String, words: [String]) {
        do {
            let session = LanguageModelSession(instructions: ListToDescribe.instructions(locale))
            let said = try await session.respond(to: list.prompt, generating: GeneratedListDescription.self,
                                                 options: GenerationOptions(samplingMode: .greedy, maximumResponseTokens: 300)).content
            return (said.line, said.belongs)
        } catch where Self.isBusy(error) {
            throw ListDescriberBusy()
        }
    }

    private static func isBusy(_ error: any Error) -> Bool {
        if #available(iOS 27.0, macOS 27.0, *) {
            if error is SystemLanguageModel.Error { return true }
            if case .rateLimited? = error as? LanguageModelError { return true }
            if case .concurrentRequests? = error as? LanguageModelSession.Error { return true }
        }
        switch error as? LanguageModelSession.GenerationError {
        case .rateLimited, .assetsUnavailable, .concurrentRequests: return true
        default: return false
        }
    }
}

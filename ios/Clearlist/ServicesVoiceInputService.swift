//
//  VoiceInputService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

#if canImport(UIKit)
import AVFoundation
import Combine
import Foundation
import Speech

// MARK: - Voice Input Service

enum VoiceInputError: Error {
    /// Speech recognition or microphone access was refused.
    case permissionDenied
    /// No recogniser for the current locale, or it is temporarily unavailable.
    case recognizerUnavailable
    /// No usable audio input route (e.g. during a phone call).
    case noAudioInput
}

/// Where the microphone stands, without AVFoundation's types.
enum MicrophonePermission: Equatable {
    case granted, denied, undetermined
}

/// Speech-recognition and microphone permission, so tests never touch the real ones.
@MainActor
protocol VoiceInputAuthorization {
    var speechStatus: SFSpeechRecognizerAuthorizationStatus { get }
    func requestSpeech() async -> SFSpeechRecognizerAuthorizationStatus
    var microphone: MicrophonePermission { get }
    func requestMicrophone() async -> Bool
}

@MainActor
struct SystemVoiceInputAuthorization: VoiceInputAuthorization {
    nonisolated init() {}

    var speechStatus: SFSpeechRecognizerAuthorizationStatus { SFSpeechRecognizer.authorizationStatus() }

    func requestSpeech() async -> SFSpeechRecognizerAuthorizationStatus {
        await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { status in
                continuation.resume(returning: status)
            }
        }
    }

    var microphone: MicrophonePermission {
        switch AVAudioApplication.shared.recordPermission {
        case .granted: return .granted
        case .undetermined: return .undetermined
        default: return .denied
        }
    }

    func requestMicrophone() async -> Bool { await AVAudioApplication.requestRecordPermission() }
}

/// On-device speech recognition service.
/// All UI-facing state is published on the main actor.
@MainActor
final class VoiceInputService: ObservableObject {

    @Published var isRecording = false
    @Published var transcript  = ""
    @Published var authStatus: SFSpeechRecognizerAuthorizationStatus = .notDetermined

    private let recognizer = SFSpeechRecognizer(locale: .autoupdatingCurrent)
    private var audioEngine:      AVAudioEngine?
    private var request:          SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask:  SFSpeechRecognitionTask?
    private var isSessionActive = false
    private let authorization: VoiceInputAuthorization

    init(authorization: VoiceInputAuthorization = SystemVoiceInputAuthorization()) {
        self.authorization = authorization
        authStatus = authorization.speechStatus
    }

    // MARK: - Recording

    /// Asks for speech-recognition and microphone access if not yet decided,
    /// then starts recording. Throws `permissionDenied` when either is refused.
    func start() async throws {
        if authStatus == .notDetermined {
            authStatus = await authorization.requestSpeech()
        }
        guard authStatus == .authorized else { throw VoiceInputError.permissionDenied }

        switch authorization.microphone {
        case .granted:
            break
        case .undetermined:
            guard await authorization.requestMicrophone() else { throw VoiceInputError.permissionDenied }
        case .denied:
            throw VoiceInputError.permissionDenied
        }
        // The screen may have closed while a permission prompt was up: don't
        // open the microphone for a view that is no longer there.
        try Task.checkCancellation()
        try startRecording()
    }

    private func startRecording() throws {
        stopRecording()   // clean up any previous session
        guard let recognizer, recognizer.isAvailable else { throw VoiceInputError.recognizerUnavailable }

        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .measurement, options: .duckOthers)
        try session.setActive(true, options: .notifyOthersOnDeactivation)
        isSessionActive = true

        let engine = AVAudioEngine()
        audioEngine = engine
        let req = SFSpeechAudioBufferRecognitionRequest()
        req.shouldReportPartialResults  = true
        // Keep grocery dictation on the device whenever the locale supports it.
        req.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
        request = req

        do {
            let inputNode = engine.inputNode
            let format    = inputNode.outputFormat(forBus: 0)
            // Without an input route the format is 0 ch / 0 Hz, and installing a
            // tap with it raises an Objective-C exception that can't be caught.
            guard format.channelCount > 0, format.sampleRate > 0 else { throw VoiceInputError.noAudioInput }
            inputNode.removeTap(onBus: 0)
            inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak req] buffer, _ in
                req?.append(buffer)
            }
            engine.prepare()
            try engine.start()
        } catch {
            stopRecording()
            throw error
        }

        transcript  = ""
        isRecording = true

        recognitionTask = recognizer.recognitionTask(with: req) { [weak self] result, error in
            let text = result?.bestTranscription.formattedString
            let isFinished = error != nil || result?.isFinal == true
            Task { @MainActor in
                // Ignore late callbacks from a session that was stopped or replaced.
                guard let self, self.request === req else { return }
                if let text { self.transcript = text }
                if isFinished { self.stopRecording() }
            }
        }
    }

    func stopRecording() {
        audioEngine?.stop()
        audioEngine?.inputNode.removeTap(onBus: 0)
        request?.endAudio()
        recognitionTask?.cancel()
        audioEngine     = nil
        request         = nil
        recognitionTask = nil
        isRecording     = false
        if isSessionActive {
            // Lets music or podcasts the recording ducked resume.
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            isSessionActive = false
        }
        // NOTE: transcript is intentionally preserved so callers can read it after stopping.
    }

    // MARK: - Parsing

    /// Splits a spoken phrase into individual item names (the shared companion rules).
    static func parseItems(from transcript: String) -> [String] {
        ItemNameSplitting.names(in: transcript)
    }
}
#endif

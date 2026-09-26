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

    init() {
        authStatus = SFSpeechRecognizer.authorizationStatus()
    }

    // MARK: - Permission

    func requestPermission() async {
        authStatus = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { status in
                continuation.resume(returning: status)
            }
        }
        guard authStatus == .authorized else { return }
        // Also request microphone (AVAudioApplication is the iOS 17+ replacement for AVAudioSession)
        _ = await AVAudioApplication.requestRecordPermission()
    }

    // MARK: - Recording

    func startRecording() throws {
        stopRecording()   // clean up any previous session

        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .measurement, options: .duckOthers)
        try session.setActive(true, options: .notifyOthersOnDeactivation)

        let engine  = AVAudioEngine()
        let req     = SFSpeechAudioBufferRecognitionRequest()
        req.shouldReportPartialResults  = true
        // Keep grocery dictation on the device whenever the locale supports it.
        req.requiresOnDeviceRecognition = recognizer?.supportsOnDeviceRecognition ?? false

        let inputNode = engine.inputNode
        let format    = inputNode.outputFormat(forBus: 0)
        inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak req] buffer, _ in
            req?.append(buffer)
        }

        engine.prepare()
        try engine.start()

        transcript  = ""
        isRecording = true
        audioEngine = engine
        request     = req

        recognitionTask = recognizer?.recognitionTask(with: req) { [weak self] result, error in
            guard let self else { return }
            if let result {
                Task { @MainActor in
                    self.transcript = result.bestTranscription.formattedString
                }
            }
            if error != nil || result?.isFinal == true {
                Task { @MainActor in self.stopRecording() }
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
        // NOTE: transcript is intentionally preserved so callers can read it after stopping.
    }

    // MARK: - Parsing

    /// Splits a spoken phrase into individual item names.
    /// Separators: commas, semicolons, "and", "also".
    static func parseItems(from transcript: String) -> [String] {
        var text = transcript
        text = text.replacingOccurrences(of: " and ", with: ",", options: .caseInsensitive)
        text = text.replacingOccurrences(of: " also ", with: ",", options: .caseInsensitive)
        text = text.replacingOccurrences(of: ";", with: ",")
        return text
            .components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }
}
#endif

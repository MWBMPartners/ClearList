//
//  PermissionDeniedTests.swift
//  ClearlistTests
//
//  When the microphone, speech recognition, Photos or location is refused, nothing starts and the
//  right state shows. Every permission here is a stand-in: no real prompt or setting is touched.
//

#if canImport(UIKit)
import CoreLocation
import Foundation
import Photos
import Speech
import Testing
@testable import Clearlist

// MARK: - Microphone and speech

@MainActor
@Suite struct VoiceInputPermissionTests {

    @MainActor
    private final class FakeAuthorization: VoiceInputAuthorization {
        var speechStatus: SFSpeechRecognizerAuthorizationStatus
        var speechAnswer: SFSpeechRecognizerAuthorizationStatus
        var microphone: MicrophonePermission
        var microphoneAnswer: Bool
        private(set) var speechRequests = 0
        private(set) var microphoneRequests = 0

        init(speech: SFSpeechRecognizerAuthorizationStatus = .authorized, speechAnswer: SFSpeechRecognizerAuthorizationStatus = .authorized,
             microphone: MicrophonePermission = .granted, microphoneAnswer: Bool = true) {
            speechStatus = speech
            self.speechAnswer = speechAnswer
            self.microphone = microphone
            self.microphoneAnswer = microphoneAnswer
        }

        func requestSpeech() async -> SFSpeechRecognizerAuthorizationStatus { speechRequests += 1; return speechAnswer }
        func requestMicrophone() async -> Bool { microphoneRequests += 1; return microphoneAnswer }
    }

    private func expectDenied(_ service: VoiceInputService) async {
        do {
            try await service.start()
            Issue.record("start() should have thrown")
        } catch let error as VoiceInputError {
            #expect(error == .permissionDenied)
        } catch {
            Issue.record("unexpected error \(error)")
        }
        #expect(!service.isRecording)
        #expect(service.transcript.isEmpty)
    }

    @Test func deniedMicrophoneNeverStarts() async {
        let auth = FakeAuthorization(microphone: .denied)
        let service = VoiceInputService(authorization: auth)
        await expectDenied(service)
        #expect(auth.microphoneRequests == 0, "a refusal is final: it is not asked again")
    }

    @Test func deniedOrRestrictedSpeechRecognitionNeverStartsOrAsksTheMicrophone() async {
        for status in [SFSpeechRecognizerAuthorizationStatus.denied, .restricted] {
            let auth = FakeAuthorization(speech: status)
            let service = VoiceInputService(authorization: auth)
            #expect(service.authStatus == status)
            await expectDenied(service)
            #expect(auth.speechRequests == 0)
            #expect(auth.microphoneRequests == 0)
        }
    }

    @Test func refusingTheSpeechPromptStopsBeforeTheMicrophoneIsAsked() async {
        let auth = FakeAuthorization(speech: .notDetermined, speechAnswer: .denied)
        let service = VoiceInputService(authorization: auth)
        await expectDenied(service)
        #expect(auth.speechRequests == 1)
        #expect(service.authStatus == .denied)
        #expect(auth.microphoneRequests == 0)
    }

    @Test func refusingTheMicrophonePromptNeverStarts() async {
        let auth = FakeAuthorization(microphone: .undetermined, microphoneAnswer: false)
        let service = VoiceInputService(authorization: auth)
        await expectDenied(service)
        #expect(auth.microphoneRequests == 1)
    }

    @Test func aScreenClosedDuringThePromptNeverOpensTheMicrophone() async {
        let auth = FakeAuthorization()
        let service = VoiceInputService(authorization: auth)
        let task = Task { try await service.start() }
        task.cancel()
        do {
            try await task.value
            Issue.record("start() should have been cancelled")
        } catch is CancellationError {
        } catch {
            Issue.record("unexpected error \(error)")
        }
        #expect(!service.isRecording)
    }
}

// MARK: - Photos

@MainActor
@Suite struct ReceiptPhotoPermissionTests {

    @MainActor
    private final class FakeLibrary: ReceiptPhotoLibrary {
        var current: PHAuthorizationStatus
        var answer: PHAuthorizationStatus
        private(set) var requests = 0
        private(set) var fetches = 0
        init(_ current: PHAuthorizationStatus, answer: PHAuthorizationStatus = .denied) {
            self.current = current
            self.answer = answer
        }
        func status() -> PHAuthorizationStatus { current }
        func requestAccess() async -> PHAuthorizationStatus { requests += 1; return answer }
        func recentImages(since: Date, limit: Int) -> [PHAsset] { fetches += 1; return [] }
    }

    private func defaults(enabled: Bool = true) -> UserDefaults {
        let name = "ReceiptPhotoPermissionTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        defaults.set(enabled, forKey: "clearlist.autoDetectReceipts")
        return defaults
    }

    private func scan(_ library: FakeLibrary, enabled: Bool = true) async -> ReceiptPhotoDetector {
        let detector = ReceiptPhotoDetector(library: library, defaults: defaults(enabled: enabled))
        detector.scanRecentPhotosIfNeeded()
        await detector.waitForScan()
        return detector
    }

    @Test func deniedPhotosNeverScans() async {
        for status in [PHAuthorizationStatus.denied, .restricted] {
            let library = FakeLibrary(status)
            let detector = await scan(library)
            #expect(library.fetches == 0, "\(status.rawValue)")
            #expect(library.requests == 0)
            #expect(!detector.showBanner && detector.detectedImage == nil && detector.detectedAssetIdentifier == nil)
        }
    }

    @Test func refusingThePhotosPromptNeverScans() async {
        let library = FakeLibrary(.notDetermined, answer: .denied)
        let detector = await scan(library)
        #expect(library.requests == 1)
        #expect(library.fetches == 0)
        #expect(!detector.showBanner)
    }

    @Test func grantedOrLimitedPhotosScanOnce() async {
        for status in [PHAuthorizationStatus.authorized, .limited] {
            let library = FakeLibrary(status)
            _ = await scan(library)
            #expect(library.fetches == 1, "\(status.rawValue)")
            #expect(library.requests == 0)
        }
        let library = FakeLibrary(.notDetermined, answer: .authorized)
        _ = await scan(library)
        #expect(library.requests == 1 && library.fetches == 1)
    }

    @Test func detectionTurnedOffNeverAsksOrScans() async {
        let library = FakeLibrary(.notDetermined, answer: .authorized)
        _ = await scan(library, enabled: false)
        #expect(library.requests == 0 && library.fetches == 0)
    }
}

// MARK: - Location

@MainActor
@Suite struct LocationPermissionTests {

    @MainActor
    private final class FakeAccess: LocationAccess {
        var status: CLAuthorizationStatus
        private(set) var whenInUse = 0
        private(set) var always = 0
        private(set) var fixes = 0
        init(_ status: CLAuthorizationStatus) { self.status = status }
        func requestWhenInUse() { whenInUse += 1 }
        func requestAlways() { always += 1 }
        func requestLocation() { fixes += 1 }
    }

    private func answer(_ service: LocationService) -> (called: Int, location: CLLocation?) {
        var called = 0
        var got: CLLocation?
        service.requestCurrentLocation { called += 1; got = $0 }
        return (called, got)
    }

    @Test func deniedOrRestrictedLocationAnswersAtOnceWithNoFixAndNeverAsks() {
        for status in [CLAuthorizationStatus.denied, .restricted] {
            let access = FakeAccess(status)
            let service = LocationService(access: access)
            #expect(service.isDenied)
            #expect(!service.isAuthorized)
            #expect(service.arrivalAlertsNeedSettings)
            let reply = answer(service)
            #expect(reply.called == 1, "the caller never hangs")
            #expect(reply.location == nil)
            #expect(access.fixes == 0 && access.whenInUse == 0 && access.always == 0)
            service.refreshCurrentLocation()
            #expect(access.fixes == 0)
        }
    }

    @Test func aFixRequestedBeforeAnswerWaitsForThePromptNotForAFix() {
        let access = FakeAccess(.notDetermined)
        let service = LocationService(access: access)
        var called = 0
        service.requestCurrentLocation { _ in called += 1 }
        #expect(access.whenInUse == 1)
        #expect(access.fixes == 0)
        #expect(called == 0)
        #expect(!service.isDenied && !service.isAuthorized)
    }

    @Test func grantedLocationAsksForOneFix() {
        let access = FakeAccess(.authorizedWhenInUse)
        let service = LocationService(access: access)
        var called = 0
        service.requestCurrentLocation { _ in called += 1 }
        service.refreshCurrentLocation()
        #expect(access.fixes == 2)
        #expect(called == 0, "answered when the fix arrives")
        #expect(service.isAuthorized && !service.isDenied)
        #expect(!service.canSendArrivalAlerts)
    }

    @Test func arrivalAlertsNeedSettingsOnlyOnceAlwaysWasAskedFor() {
        let key = "clearlist.location.requestedAlways"
        let saved = UserDefaults.standard.object(forKey: key)
        defer { UserDefaults.standard.set(saved, forKey: key) }
        UserDefaults.standard.set(false, forKey: key)
        let whenInUse = LocationService(access: FakeAccess(.authorizedWhenInUse))
        #expect(!whenInUse.arrivalAlertsNeedSettings)
        UserDefaults.standard.set(true, forKey: key)
        #expect(whenInUse.arrivalAlertsNeedSettings)
        let always = LocationService(access: FakeAccess(.authorizedAlways))
        #expect(!always.arrivalAlertsNeedSettings)
        #expect(always.canSendArrivalAlerts)
    }
}
#endif

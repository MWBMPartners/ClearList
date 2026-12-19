//
//  ShoppingActivityPushTests.swift
//  ClearlistTests
//
//  Push-updated shopping activities (docs/widgets/DESIGN.md §6.5, API_CONTRACT §3.4a), through a fake ActivityKit
//  centre and a fake registrar: which activities ask for `pushType: .token`, what each token update registers, and
//  when the registration ends. Every server failure is ignored (the registrar's calls don't throw).
//

#if canImport(ActivityKit) && os(iOS)
import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ShoppingActivityPushTests {
    private typealias Attributes = ShoppingActivityAttributes
    private typealias State = ShoppingActivityAttributes.ContentState

    @MainActor
    private final class FakeCentre: ShoppingActivityCentre {
        var areActivitiesEnabled = true
        var running: [ShoppingActivitySnapshot] = []
        private(set) var pushRequests: [Bool] = []
        private(set) var updates: [String] = []
        private var tokenHandlers: [String: @MainActor (String) -> Void] = [:]
        private var endedHandlers: [String: @MainActor () -> Void] = [:]
        private var next = 0

        func activities() -> [ShoppingActivitySnapshot] { running }
        func request(attributes: Attributes, state: State, staleDate: Date) throws -> String {
            try request(attributes: attributes, state: state, staleDate: staleDate, usesPush: false)
        }
        func request(attributes: Attributes, state: State, staleDate: Date, usesPush: Bool) throws -> String {
            pushRequests.append(usesPush)
            next += 1
            let id = "A\(next)"
            running.append(.init(id: id, attributes: attributes, state: state, staleDate: staleDate, isCurrent: true))
            return id
        }
        func observePush(_ id: String, onToken: @escaping @MainActor (String) -> Void,
                         onEnded: @escaping @MainActor () -> Void) {
            tokenHandlers[id] = onToken
            endedHandlers[id] = onEnded
        }
        func update(_ id: String, state: State, staleDate: Date?) async { updates.append(id) }
        func end(_ ids: [String], finalState: State?, dismissal: ShoppingActivityDismissal) async {
            running.removeAll { ids.contains($0.id) }
        }
        func issueToken(_ hex: String, for id: String) { tokenHandlers[id]?(hex) }
        func systemEnded(_ id: String) { endedHandlers[id]?() }
    }

    @MainActor
    private final class FakeRegistrar: LiveActivityRegistering {
        var isAuthenticated = true
        var deviceToken: String? = "ab12cd34"
        private(set) var calls: [String] = []
        private(set) var registered: [(device: String, lists: [UUID], token: String)] = []
        func register(deviceToken: String, lists: [UUID], activityToken: String) async {
            try? await Task.sleep(for: .milliseconds(3))
            calls.append("register")
            registered.append((deviceToken, lists, activityToken))
        }
        func end(deviceToken: String) async {
            calls.append("end:\(deviceToken)")
        }
    }

    private func make(_ centre: FakeCentre, _ registrar: FakeRegistrar) -> ShoppingActivityService {
        ShoppingActivityService(centre: centre, accountScope: { "scope-1" }, registrar: registrar)
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func combined(_ service: ShoppingActivityService, shared: [UUID]) {
        service.startCombined(name: "Both", emoji: "🧺", totalItems: 9, checkedCount: 2, accentColorHex: "#FF9500",
                              sharedListIDs: shared)
    }

    @Test func aSharedListsActivityAsksForAPushTokenAndRegistersEachOne() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        let a = UUID(), b = UUID()
        combined(service, shared: [a, b, a])
        #expect(centre.pushRequests == [true])
        centre.issueToken("0a0b0c", for: "A1")
        await until { registrar.registered.count == 1 }
        #expect(registrar.registered[0].device == "ab12cd34")
        #expect(registrar.registered[0].lists == [a, b], "duplicates fold")
        #expect(registrar.registered[0].token == "0a0b0c")
        // The token changes: it registers again.
        centre.issueToken("0d0e0f", for: "A1")
        await until { registrar.registered.count == 2 }
        #expect(registrar.registered[1].token == "0d0e0f")
    }

    @Test func personalListsSignedOutAndDevicesWithoutATokenKeepPushTypeNil() {
        let personal = FakeCentre(), registrar = FakeRegistrar()
        combined(make(personal, registrar), shared: [])
        #expect(personal.pushRequests == [false])

        let signedOut = FakeCentre(), out = FakeRegistrar()
        out.isAuthenticated = false
        combined(make(signedOut, out), shared: [UUID()])
        #expect(signedOut.pushRequests == [false])

        let noDevice = FakeCentre(), none = FakeRegistrar()
        none.deviceToken = nil
        combined(make(noDevice, none), shared: [UUID()])
        #expect(noDevice.pushRequests == [false])
    }

    @Test func atMostTwentyListsAreRegistered() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: (0..<25).map { _ in UUID() })
        centre.issueToken("aa", for: "A1")
        await until { registrar.registered.count == 1 }
        #expect(registrar.registered[0].lists.count == 20)
    }

    @Test func endingTheActivityEndsTheRegistration() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: [UUID()])
        service.end(checkedCount: 9, total: 9)
        await until { registrar.calls.contains("end:ab12cd34") }
        #expect(registrar.calls == ["end:ab12cd34"])
    }

    @Test func endAllAndTheSystemEndingItAlsoEndTheRegistration() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: [UUID()])
        service.endAll()
        await until { !registrar.calls.isEmpty }
        #expect(registrar.calls == ["end:ab12cd34"])

        let centre2 = FakeCentre(), registrar2 = FakeRegistrar()
        let service2 = make(centre2, registrar2)
        combined(service2, shared: [UUID()])
        centre2.systemEnded("A1")
        await until { !registrar2.calls.isEmpty }
        #expect(registrar2.calls == ["end:ab12cd34"])
        // A second end of the same activity says nothing more.
        centre2.systemEnded("A1")
        service2.endAll()
        try? await Task.sleep(for: .milliseconds(40))
        #expect(registrar2.calls.count <= 2)
    }

    @Test func aTokenThatArrivesAfterTheEndRegistersNothing() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: [UUID()])
        service.endAll()
        await until { !registrar.calls.isEmpty }
        centre.issueToken("late", for: "A1")
        try? await Task.sleep(for: .milliseconds(40))
        #expect(registrar.registered.isEmpty)
    }

    @Test func aNewTripsRegistrationIsNeverUndoneByTheOldTripsEnd() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: [UUID()])
        combined(service, shared: [UUID()])   // ends A1 (and its registration), starts A2
        centre.issueToken("bb", for: "A2")
        await until { registrar.registered.count == 1 }
        #expect(registrar.calls == ["end:ab12cd34", "register"], "the end goes first, the register after it")
    }

    @Test func aStyleChangeUpdatesEachRunningShoppingActivityButNotAReceiptScan() async {
        let centre = FakeCentre(), registrar = FakeRegistrar()
        let service = make(centre, registrar)
        combined(service, shared: [])
        _ = service.startReceiptScan()
        service.restyle()
        await until { !centre.updates.isEmpty }
        #expect(centre.updates == ["A1"])
    }
}
#endif

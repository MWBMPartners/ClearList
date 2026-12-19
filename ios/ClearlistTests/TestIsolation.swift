//
//  TestIsolation.swift
//  ClearlistTests
//
//  The App Group is one shared store: the real `group.com.mwbm.Clearlist` defaults, which the app code under test reads
//  and writes by name. Swift Testing runs different suites at the same time, and `.serialized` orders only the tests
//  inside one suite, so two suites that touch the App Group (the widget snapshot, the notices, the toggle and review
//  queues, the style mirror) could overwrite each other's state: WI-2b saw `CompanionReviewTests` fail beside the
//  older App Group suites, and pass alone.
//
//  `.appGroupExclusive` closes that. It runs each test of a suite that carries it while holding one process-wide gate,
//  so no two such tests overlap, whatever suite they are in. Tests in other suites still run in parallel. Mark every
//  suite that reads or writes the App Group, or the inbox folder, with it.
//

import Testing

/// A mutex a test can wait on: first come, first served.
actor AppGroupGate {
    static let shared = AppGroupGate()

    private var held = false
    private var waiting: [CheckedContinuation<Void, Never>] = []

    func acquire() async {
        guard held else { held = true; return }
        await withCheckedContinuation { waiting.append($0) }
    }

    func release() {
        if waiting.isEmpty { held = false } else { waiting.removeFirst().resume() }
    }
}

nonisolated struct AppGroupExclusiveTrait: SuiteTrait, TestTrait, TestScoping {
    /// Applies to every test in the suite, and in suites nested inside it.
    var isRecursive: Bool { true }

    nonisolated(nonsending) func provideScope(for test: Test, testCase: Test.Case?, performing function: @Sendable () async throws -> Void) async throws {
        // The suite's own scope has no test case: only the test cases take the gate (holding it for the whole suite
        // would make each test wait on its own suite).
        guard testCase != nil else { return try await function() }
        await AppGroupGate.shared.acquire()
        do { try await function() } catch {
            await AppGroupGate.shared.release()
            throw error
        }
        await AppGroupGate.shared.release()
    }
}

extension Trait where Self == AppGroupExclusiveTrait {
    /// Runs the test alone among the tests that use the App Group.
    static var appGroupExclusive: Self { Self() }
}

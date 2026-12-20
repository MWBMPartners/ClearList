//
//  PushE2ETests.swift
//  ClearlistTests
//
//  End-to-end sealed push alerts (docs/gdpr/PUSH_E2E.md): the shared vectors (supabase/tests/push-e2e-vectors.json,
//  copied into this bundle by a build phase), the notification content the extension builds, the tap fallback,
//  and the key ring's rotation.
//

import Foundation
import Testing
import UserNotifications
@testable import Clearlist

extension PushKeyRing {
    /// A ring of its own in the Keychain, without the access group an unsigned host lacks.
    static func isolated() -> PushKeyRing {
        PushKeyRing(keychain: PushKeychain(service: "com.mwbm.Clearlist.push-e2e.test.\(UUID().uuidString)", accessGroup: nil))
    }
}

private final class PushVectorsBundleToken {}

private enum PushVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: PushVectorsBundleToken.self).url(forResource: "push-e2e-vectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
                .appendingPathComponent("supabase/tests/push-e2e-vectors.json")
        do { return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any] }
        catch { fatalError("push-e2e-vectors.json: \(error)") }
    }()

    static var vectors: [[String: Any]] { root["vectors"] as! [[String: Any]] }
    static var failures: [[String: Any]] { root["failures"] as! [[String: Any]] }
    static var rotation: [String: Any] { root["rotation"] as! [String: Any] }

    /// The lookup a device would have for these keys, by kid.
    static func lookup(_ keys: [String]) -> (String) -> Data? {
        var byKid: [String: Data] = [:]
        for key in keys { if let data = Data(base64Encoded: key) { byKid[PushE2E.kid(of: data)] = data } }
        return { byKid[$0] }
    }

    static func alert(_ row: [String: Any]) -> PushE2E.Opened {
        let alert = row["alert"] as! [String: Any]
        return PushE2E.Opened(title: alert["title"] as! String, body: alert["body"] as! String,
                              thread: alert["thread"] as? String, data: alert["data"] as! [String: String])
    }
}

@Suite struct PushE2ETests {
    @Test func everyVectorOpensToItsAlert() {
        #expect(PushVectors.vectors.count == 5)
        for row in PushVectors.vectors {
            let name = row["name"] as! String
            #expect(PushE2E.kid(of: Data(base64Encoded: row["key"] as! String)!) == row["kid"] as? String, "\(name) kid")
            let opened = PushE2E.open(envelope: row["envelope"] as! [String: Any], keyForKid: PushVectors.lookup([row["key"] as! String]))
            #expect(opened == PushVectors.alert(row), "\(name)")
            // FCM's string version opens too.
            let fcm = PushE2E.open(envelope: row["fcm_data"] as! [String: Any], keyForKid: PushVectors.lookup([row["key"] as! String]))
            #expect(fcm == PushVectors.alert(row), "\(name) fcm")
        }
    }

    @Test func everyFailureGivesNothing() {
        #expect(!PushVectors.failures.isEmpty)
        for row in PushVectors.failures {
            let opened = PushE2E.open(envelope: row["envelope"] as! [String: Any],
                                      keyForKid: PushVectors.lookup(row["keys"] as! [String]))
            #expect(opened == nil, "\(row["name"] as? String ?? "")")
        }
    }

    @Test func aSupersededKeyStillOpensTheAlert() {
        let rotation = PushVectors.rotation
        let opened = PushE2E.open(envelope: rotation["envelope"] as! [String: Any],
                                  keyForKid: PushVectors.lookup(rotation["keys"] as! [String]))
        #expect(opened == PushVectors.alert(rotation))
        // Without the older key it can't.
        let newest = [(rotation["keys"] as! [String])[0]]
        #expect(PushE2E.open(envelope: rotation["envelope"] as! [String: Any], keyForKid: PushVectors.lookup(newest)) == nil)
    }

    @Test func theExtensionsContentCarriesTheTitleBodyThreadAndRoutingIds() throws {
        let row = PushVectors.vectors[1]   // a bill
        let content = UNMutableNotificationContent()
        content.title = "ClearList"
        content.body = "New activity"
        content.categoryIdentifier = "inbox-category"
        content.userInfo = row["apns"] as! [String: Any]
        let built = try #require(PushE2E.opened(content, keyForKid: PushVectors.lookup([row["key"] as! String])))
        #expect(built.title == "🍽️ Dinner")
        #expect(built.body == "Sam scanned a receipt at Dishoom — pick what you had")
        #expect(built.threadIdentifier == "3f0c9a1e-5b2d-4e7f-9a81-6c4d2e1f0b37")
        #expect(built.categoryIdentifier == "inbox-category")
        #expect(built.userInfo["e2e"] == nil)
        #expect(built.userInfo["aps"] != nil)
        let route = try #require(AlertRoute(userInfo: built.userInfo))
        #expect(route.listID == "3f0c9a1e-5b2d-4e7f-9a81-6c4d2e1f0b37")
        #expect(route.billID == "9c8b7a6d-5e4f-4321-8fed-cba987654321")
    }

    @Test func aFailureOrAPlaintextAlertLeavesTheContentToTheCaller() {
        let row = PushVectors.vectors[1]
        let content = UNMutableNotificationContent()
        content.userInfo = row["apns"] as! [String: Any]
        #expect(PushE2E.opened(content, keyForKid: { _ in nil }) == nil)
        let plain = UNMutableNotificationContent()
        plain.userInfo = ["listID": UUID().uuidString]
        #expect(PushE2E.opened(plain, keyForKid: { _ in nil }) == nil)
    }

    @Test func aTapRoutesFromTheEnvelopeWhenTheExtensionDidNotRun() throws {
        let row = PushVectors.vectors[1]
        let info = PushE2E.routingInfo(row["apns"] as! [String: Any], keyForKid: PushVectors.lookup([row["key"] as! String]))
        let route = try #require(AlertRoute(userInfo: info))
        #expect(route.billID == "9c8b7a6d-5e4f-4321-8fed-cba987654321")
        #expect(info["e2e"] == nil)
    }

    @Test func anEnvelopeThatWontOpenStillOpensTheInboxOrTheApp() throws {
        let inbox = PushVectors.vectors[3]   // inbox urgent
        let broken = PushE2E.routingInfo(inbox["apns"] as! [String: Any], keyForKid: { _ in nil })
        #expect(InboxNotifyRoute(userInfo: broken)?.kind == "digest")
        let list = PushVectors.vectors[0]
        let listInfo = PushE2E.routingInfo(list["apns"] as! [String: Any], keyForKid: { _ in nil })
        #expect(AlertRoute(userInfo: listInfo) == nil && InboxNotifyRoute(userInfo: listInfo) == nil)
        // A plaintext alert is untouched.
        let plain: [AnyHashable: Any] = ["listID": "abc"]
        #expect(PushE2E.routingInfo(plain, keyForKid: { _ in nil })["listID"] as? String == "abc")
    }

    // MARK: The key ring

    @Test func aKeyIsMadeOnceAndSentAgainUntilItIsDue() throws {
        let ring = PushKeyRing.isolated()
        defer { ring.deleteAll() }
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let first = try #require(ring.keyForRegistration(force: false, scope: "a", now: now))
        #expect(Data(base64Encoded: first)?.count == 32)
        #expect(ring.keyForRegistration(force: false, scope: "a", now: now.addingTimeInterval(86_400)) == first)
        #expect(ring.all().count == 1)
        #expect(ring.key(forKid: PushE2E.kid(of: Data(base64Encoded: first)!)) == Data(base64Encoded: first))
    }

    @Test func aNewTokenAnotherAccountOrThirtyDaysMakeANewKeyAndTheOldOneStaysSevenDays() throws {
        let ring = PushKeyRing.isolated()
        defer { ring.deleteAll() }
        let day: TimeInterval = 86_400
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        let k1 = try #require(ring.keyForRegistration(force: false, scope: "a", now: t0))
        let k2 = try #require(ring.keyForRegistration(force: true, scope: "a", now: t0.addingTimeInterval(day)))
        #expect(k2 != k1)
        let k3 = try #require(ring.keyForRegistration(force: false, scope: "b", now: t0.addingTimeInterval(2 * day)))
        #expect(k3 != k2)
        #expect(ring.all().count == 3)
        let k4 = try #require(ring.keyForRegistration(force: false, scope: "b", now: t0.addingTimeInterval(33 * day)))
        #expect(k4 != k3)
        // k1 (superseded on day 1) and k2 (day 2) are older than 7 days by day 33; k3 was superseded just now.
        let kept = Set(ring.all().map { $0.key.base64EncodedString() })
        #expect(kept == [k3, k4])
        #expect(ring.all().first { $0.key.base64EncodedString() == k4 }?.meta.supersededAt == nil)
        let later = try #require(ring.keyForRegistration(force: false, scope: "b", now: t0.addingTimeInterval(41 * day)))
        #expect(later == k4)
        #expect(Set(ring.all().map { $0.key.base64EncodedString() }) == [k4])
    }

    @Test func deletingEverythingLeavesNoKey() throws {
        let ring = PushKeyRing.isolated()
        _ = ring.keyForRegistration(force: false, scope: "a")
        _ = ring.keyForRegistration(force: true, scope: "a")
        #expect(ring.all().count == 2)
        ring.deleteAll()
        #expect(ring.all().isEmpty)
    }

    @Test func theRotationRule() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let meta = PushKeyRing.Meta(createdAt: now.timeIntervalSince1970 - 29 * 86_400, supersededAt: nil, scope: "a")
        #expect(!PushKeyRing.shouldRotate(current: meta, force: false, scope: "a", now: now))
        #expect(PushKeyRing.shouldRotate(current: nil, force: false, scope: "a", now: now))
        #expect(PushKeyRing.shouldRotate(current: meta, force: true, scope: "a", now: now))
        #expect(PushKeyRing.shouldRotate(current: meta, force: false, scope: "b", now: now))
        #expect(PushKeyRing.shouldRotate(current: meta, force: false, scope: "a", now: now.addingTimeInterval(2 * 86_400)))
    }

    @Test func aMissingFunctionAnswerIsRecognised() {
        #expect(SupabaseError.isMissingRPC(status: 404, data: Data(#"{"code":"PGRST202","message":"Could not find the function"}"#.utf8)))
        #expect(!SupabaseError.isMissingRPC(status: 404, data: Data(#"{"code":"PGRST301"}"#.utf8)))
        #expect(!SupabaseError.isMissingRPC(status: 400, data: Data(#"{"code":"PGRST202"}"#.utf8)))
        #expect(!SupabaseError.isMissingRPC(status: 404, data: Data()))
    }
}

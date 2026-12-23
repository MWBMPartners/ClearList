//
//  Curve.swift
//
//  Where the app would file a thing after each of several earlier filings (curve.mjs builds this with Filing.swift, whose people, lists
//  and phone it uses): one JSON question a line in, the offers at each stop, in order, a line out. Nothing is decided here.
//

import Foundation

/// `stops`: after how many steps of the history to ask, and on which day.
struct Curve: Decodable { struct Stop: Decodable { var after: Int, day: Int }; var me: Person, capture: Capture, stops: [Stop] }

/// The phone's storage in memory: thousands of people a run would wait on the Mac's settings.
nonisolated final class Notebook: UserDefaults, @unchecked Sendable {
    private var held: [String: Data] = [:]
    override func data(forKey key: String) -> Data? { held[key] }
    override func set(_ value: Any?, forKey key: String) { held[key] = value as? Data }
    override func removeObject(forKey key: String) { held[key] = nil }
}

@main
struct CurveProgram {
    static func main() {
        while let line = readLine() {
            let defaults = Notebook(suiteName: "clearlist-curve")!
            let data = Data(line.utf8), q = try! JSONDecoder().decode(Curve.self, from: data)
            let raw = (try! JSONSerialization.jsonObject(with: data) as! [String: Any])["capture"] as! [String: Any], seen = Filing.facts(raw["facts"] as? [String: Any] ?? [:])
            let me = Filing.Phone(q.me, defaults: defaults)
            var taken = 0, out: [[String: Any]] = []
            for stop in q.stops {
                while taken < stop.after { me.take(q.me.history[taken]); taken += 1 }
                out.append(me.offers(q.capture, seen, day: stop.day, about: nil))
            }
            print(String(decoding: try! JSONSerialization.data(withJSONObject: out, options: [.sortedKeys]), as: UTF8.self))
            fflush(stdout)
        }
    }
}

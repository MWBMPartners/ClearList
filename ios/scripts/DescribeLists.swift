// The app's own on-device reading of a list (ServicesListDescriber.swift, UtilitiesListDescription.swift) over made-up lists, for
// `supabase/eval/live/describe.mjs`. One JSON line in: { key, name, kind, items, locale, line?, words? }. One out: { key, line, words },
// or { key, skipped }. With `words` the model isn't asked: only the check on its answer runs.
import Foundation

struct Row: Decodable { var key: String, name: String, kind: String, items: [String], locale: String, line: String?, words: [String]? }

@main
struct DescribeLists {
    static func main() async {
        let describer = PhoneListDescriber()
        if CommandLine.arguments.contains("--state") { return print(describer.state(Locale(identifier: "en_GB"))) }
        while let text = readLine() {
            guard let row = try? JSONDecoder().decode(Row.self, from: Data(text.utf8)) else { exit(2) }
            var out: [String: Any] = ["key": row.key]
            let list = ListToDescribe(name: row.name, kind: row.kind, items: row.items), locale = Locale(identifier: row.locale)
            if ListToDescribe.stage(list.items.count) == 0 {
                out["skipped"] = "short"
            } else if list.isHeld {
                out["skipped"] = "sensitive"
            } else {
                do {
                    let start = Date()
                    let said = if let words = row.words { (line: row.line ?? "", words: words) } else { try await describer.describe(list, locale: locale) }
                    out["ms"] = Int(Date().timeIntervalSince(start) * 1000)
                    out["said"] = said.words
                    if let kept = ListDescription(line: said.line, words: said.words, of: list, locale: locale) {
                        out["words"] = kept.words
                        out["line"] = kept.line
                    } else { out["skipped"] = "nothing kept" }
                } catch { out["skipped"] = error is ListDescriberBusy ? "busy" : "refused" }
            }
            print(String(decoding: try! JSONSerialization.data(withJSONObject: out, options: .sortedKeys), as: UTF8.self))
            fflush(stdout)
        }
    }
}

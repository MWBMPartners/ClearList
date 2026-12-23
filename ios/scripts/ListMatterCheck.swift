import Foundation

/// The server's cases for which lists start private (supabase/tests/list-matter-vectors.json), against the phone's check.
@main
struct ListMatterCheck {
    static func main() throws {
        struct File: Decodable { struct Case: Decodable { var text: String, held: Bool }; var cases: [Case] }
        let cases = try JSONDecoder().decode(File.self, from: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))).cases
        func agrees(_ check: (String, [String]) -> Bool) -> [File.Case] {
            cases.filter { item in
                let parts = item.text.components(separatedBy: "\n")
                return check(parts[0], Array(parts.dropFirst())) != item.held
            }
        }
        let before = agrees { name, words in SensitiveWords.isHeld(([name] + words).joined(separator: "\n")) }
        let wrong = agrees(ListMatter.isHeld)
        func share(_ wrong: Int) -> String { String(format: "%.1f%%", 100 * Double(cases.count - wrong) / Double(cases.count)) }
        print("list-matter: \(cases.count) cases; the captures' check agrees on \(share(before.count)), the list check on \(share(wrong.count))")
        for item in wrong { print("differs: \(item.held ? "held" : "not held") by the server: \(item.text.replacingOccurrences(of: "\n", with: " | "))") }
        if !wrong.isEmpty { exit(1) }
    }
}

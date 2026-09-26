import Foundation

/// Runs the production Foundation inbox in separate OS processes, not actors
/// sharing a mutex. Compile/run through check-inbox.sh on macOS.
@main
struct InboxConcurrencyCheck {
    static func main() throws {
        let arguments = CommandLine.arguments
        if arguments.count > 1 && arguments[1] == "writer" {
            let inbox = AppGroupInbox(directory: URL(fileURLWithPath: arguments[2]))
            let prefix = arguments[3]
            for index in 0..<50 {
                try inbox.enqueue("\(prefix)-\(index)", kind: "import", scope: "test")
            }
            return
        }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("clearlist-inbox-\(UUID())")
        defer { try? FileManager.default.removeItem(at: directory) }
        let inbox = AppGroupInbox(directory: directory)
        try inbox.activate(scope: "test")
        var children: [Process] = []
        for writer in 0..<4 {
            let child = Process()
            child.executableURL = URL(fileURLWithPath: arguments[0])
            child.arguments = ["writer", directory.path, String(writer)]
            try child.run()
            children.append(child)
        }
        var consumed = Set<String>()
        repeat {
            let batch = try inbox.read(String.self, kind: "import", scope: "test")
            for entry in batch {
                guard consumed.insert(entry.payload).inserted else { fatalError("Duplicate consumption") }
            }
            // Writers may append after the read and before this exact-ID ack.
            try inbox.acknowledge(ids: Set(batch.map(\.id)), kind: "import", scope: "test")
            Thread.sleep(forTimeInterval: 0.001)
        } while children.contains(where: \.isRunning)
        for child in children {
            child.waitUntilExit()
            guard child.terminationStatus == 0 else { fatalError("Writer failed") }
        }
        let last = try inbox.read(String.self, kind: "import", scope: "test")
        consumed.formUnion(last.map(\.payload))
        guard consumed.count == 200 else { fatalError("Lost updates: expected 200, received \(consumed.count)") }
        print("PASS: four independent processes wrote 200 operations while a consumer acknowledged exact IDs; no lost updates.")
    }
}

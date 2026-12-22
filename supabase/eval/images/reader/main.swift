// Reads every picture of a set the way the app does, with the app's own source files (build.sh compiles them):
//  1. the Smart Inbox's text sidecar (InboxOCR.read), which is what the model is sent for a picture: in V1's order, and in
//     blocks as V2 sends it;
//  2. the photo redaction of receipts and bookings (PreparedPhoto, RedactionFlow), with the server's own planner
//     answering through plan.mjs;
//  3. a second look at the painted picture, to see what can still be read on it.
// One JSON line per picture on stdout.
import CoreImage
import Foundation
import UIKit
import Vision

/// The one thing the redaction flow asks of the app: here the server's planner runs beside it.
@MainActor
final class SupabaseManager {
    static let shared = SupabaseManager()
    var planner: (([String]) throws -> RedactPlan)!
    func redactPlan(lines: [String]) async throws -> RedactPlan { try planner(lines) }
}

/// InboxOCR names this for PDFs. Its own file brings the whole share path with it, and no picture reaches it.
nonisolated enum InboxPDFTextLayer {
    static let maxPages = 0
    static func read(_ url: URL) -> (text: String?, pages: Int?) { (nil, nil) }
}

func say(_ object: [String: Any]) {
    var data = try! JSONSerialization.data(withJSONObject: object)
    data.append(10)
    FileHandle.standardOutput.write(data)
}

func codes(_ image: CGImage) -> [String] {
    let request = VNDetectBarcodesRequest()
    try? VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
    return (request.results ?? []).compactMap(\.payloadStringValue)
}

@main
struct Reader {
    static func main() async {
        let args = CommandLine.arguments
        guard args.count >= 4, let names = try? String(contentsOfFile: args[3], encoding: .utf8) else { FileHandle.standardError.write(Data("usage: reader <images> <painted> <names file> [text]; run it with read.mjs\n".utf8)); exit(2) }
        let images = URL(fileURLWithPath: args[1]), painted = URL(fileURLWithPath: args[2])
        try! FileManager.default.createDirectory(at: painted, withIntermediateDirectories: true)
        // The planner is whoever runs this: a request goes out on stdout and its answer comes back on stdin.
        SupabaseManager.shared.planner = {
            say(["plan": $0])
            guard let reply = readLine() else { throw PhotoRedactionFailure.planFailed }
            return try JSONDecoder().decode(RedactPlan.self, from: Data(reply.utf8))
        }

        for name in names.split(separator: "\n").map(String.init) {
            let url = images.appendingPathComponent(name)
            var row: [String: Any] = ["file": name]
            let mime = name.hasSuffix(".png") ? "image/png" : "image/jpeg"

            let started = Date()
            let sidecar = await InboxOCR.read(url, mime: mime)
            row["text"] = sidecar.text ?? NSNull()
            row["ms"] = Int(Date().timeIntervalSince(started) * 1000)

            row["blocks"] = await InboxOCR.read(url, mime: mime, blocks: true).text ?? NSNull()

            if args.last == "text" {
                say(row)
                continue
            }
            if let image = UIImage(contentsOfFile: url.path) {
                do {
                    let prepared = try await PreparedPhoto.read(image)
                    row["lines"] = prepared.lines
                    var plan: RedactPlan?
                    let upload = try await RedactionFlow.run(
                        lines: prepared.lines,
                        plan: { let p = try await SupabaseManager.shared.redactPlan(lines: $0); plan = p; return p },
                        paint: { try await prepared.painted($0) },
                        send: { $0 })
                    row["spans"] = (plan?.spans ?? []).map { ["line": $0.line, "start": $0.start, "end": $0.end, "kind": $0.kind] as [String: Any] }
                    let out = painted.appendingPathComponent((name as NSString).deletingPathExtension + ".jpg")
                    try upload.jpeg.write(to: out)
                    if let again = UIImage(data: upload.jpeg)?.cgImage {
                        row["paintedText"] = await InboxOCR.recognize(cgImage: again) ?? NSNull()
                        row["paintedCodes"] = codes(again)
                        row["paintedWidth"] = again.width
                    }
                } catch {
                    row["redaction"] = "\(error)"
                }
            } else {
                row["redaction"] = "unopenable"
            }
            say(row)
        }
    }
}

//
//  ClaudeReceiptTests.swift
//  ClearlistTests
//
//  The direct Claude route of receipt reading (`ClaudeReceiptService.parse(image:)` with the user's own key; TB1 IOS-T08):
//  the Messages API request, the reply read by block type and `stop_reason`, and the receipt's figures from the JSON it
//  carries. The key is a fake one put in the Keychain for the test and put back after; api.anthropic.com is answered by
//  `ClaudeStub`, a URLProtocol on `URLSession.shared`, so nothing leaves the device. Signed out (the test host), the Edge
//  route isn't taken.
//

#if canImport(UIKit)
import Foundation
import Testing
import UIKit
@testable import Clearlist

/// Answers api.anthropic.com (and a probe host) in place of the network, recording each request with its body.
final class ClaudeStub: URLProtocol {
    static let probeHost = "claude-stub.invalid"
    private static let lock = NSLock()
    nonisolated(unsafe) private static var reply: (status: Int, body: Data) = (200, Data())
    nonisolated(unsafe) private static var seen: [(request: URLRequest, body: Data)] = []

    static func answer(_ status: Int, _ body: Data) {
        lock.lock(); defer { lock.unlock() }
        reply = (status, body)
    }

    static func answer(_ status: Int, json: Any) {
        answer(status, (try? JSONSerialization.data(withJSONObject: json)) ?? Data())
    }

    static var requests: [(request: URLRequest, body: Data)] {
        lock.lock(); defer { lock.unlock() }
        return seen
    }

    static func reset() {
        lock.lock(); defer { lock.unlock() }
        seen = []
        reply = (200, Data())
    }

    override class func canInit(with request: URLRequest) -> Bool {
        ["api.anthropic.com", probeHost].contains(request.url?.host ?? "")
    }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        var body = request.httpBody ?? Data()
        if body.isEmpty, let stream = request.httpBodyStream {
            stream.open()
            var buffer = [UInt8](repeating: 0, count: 65_536)
            while stream.hasBytesAvailable {
                let read = stream.read(&buffer, maxLength: buffer.count)
                if read <= 0 { break }
                body.append(buffer, count: read)
            }
            stream.close()
        }
        let (status, data): (Int, Data) = {
            Self.lock.lock(); defer { Self.lock.unlock() }
            Self.seen.append((request, body))
            return Self.reply
        }()
        let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

@MainActor
@Suite(.serialized) struct ClaudeReceiptTests {
    nonisolated private static let key = "sk-ant-test-not-a-real-key"

    /// A small receipt photo (the route uploads whatever it's given, as JPEG).
    private func photo() -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 24, height: 32)).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 24, height: 32))
        }
    }

    /// Runs `body` with the stub answering and a personal key in the Keychain, then puts back whatever key was there.
    private func withPersonalKey(_ key: String? = ClaudeReceiptTests.key, _ body: () async throws -> Void) async throws {
        try #require(!SupabaseManager.shared.isAuthenticated, "Signed out, so the direct route is the one taken")
        let previous = KeychainService.get(account: ClaudeReceiptService.keychainAccount)
        URLProtocol.registerClass(ClaudeStub.self)
        ClaudeStub.reset()
        defer {
            URLProtocol.unregisterClass(ClaudeStub.self)
            ClaudeStub.reset()
            KeychainService.set(previous, forAccount: ClaudeReceiptService.keychainAccount)
        }
        KeychainService.set(key, forAccount: ClaudeReceiptService.keychainAccount)
        #expect(ClaudeReceiptService.apiKey == key, "The test key is in the Keychain")
        // The stub answers URLSession.shared before anything is sent to api.anthropic.com.
        ClaudeStub.answer(204, Data())
        let (_, probe) = try await URLSession.shared.data(from: URL(string: "https://\(ClaudeStub.probeHost)/probe")!)
        try #require((probe as? HTTPURLResponse)?.statusCode == 204, "The stub answers instead of the network")
        ClaudeStub.reset()
        try await body()
    }

    /// A Messages API reply: `blocks` as its content, finished with `stop`.
    private func reply(_ blocks: [[String: Any]], stop: String = "end_turn") -> [String: Any] {
        ["id": "msg_test", "type": "message", "role": "assistant", "model": "claude-test", "stop_reason": stop, "content": blocks,
         "usage": ["input_tokens": 1, "output_tokens": 1]]
    }

    private let receiptJSON = """
    ```json
    {"storeName": "Tesco", "date": "2026-11-01", "paymentMethod": "Card", "subtotal": 5.10, "tax": 0.50, "total": null,
     "items": [
       {"name": "Semi Skimmed Milk 4 Pints", "normalizedName": "semi skimmed milk", "quantity": 2, "unitPrice": 1.25,
        "totalPrice": 2.50, "confidence": 0.95},
       {"name": "Bread", "totalPrice": 1.10},
       {"name": "Eggs 6 Pack", "normalizedName": "eggs", "quantity": 3, "totalPrice": 3.00, "confidence": 0.5},
       {"name": "Clubcard Saving", "totalPrice": -1.00, "confidence": 1},
       {"name": "No price"}
     ]}
    ```
    """

    @Test func extractsTextFromMessagesReply() async throws {
        try await withPersonalKey {
            // Adaptive thinking: an (empty) thinking block comes first; the receipt is in the text block.
            ClaudeStub.answer(200, json: reply([["type": "thinking", "thinking": "", "signature": "sig"],
                                                ["type": "text", "text": receiptJSON]]))
            let receipt = try await ClaudeReceiptService.parse(image: photo())

            // One request: the Messages API with the personal key.
            let sent = try #require(ClaudeStub.requests.first)
            #expect(ClaudeStub.requests.count == 1)
            #expect(sent.request.httpMethod == "POST" && sent.request.url?.absoluteString == "https://api.anthropic.com/v1/messages")
            #expect(sent.request.value(forHTTPHeaderField: "x-api-key") == Self.key)
            #expect(sent.request.value(forHTTPHeaderField: "anthropic-version") == "2023-06-01")
            let body = try #require(try JSONSerialization.jsonObject(with: sent.body) as? [String: Any])
            let content = try #require(((body["messages"] as? [[String: Any]])?.first?["content"]) as? [[String: Any]])
            let image = try #require(content.first?["source"] as? [String: Any])
            #expect(content.first?["type"] as? String == "image" && image["media_type"] as? String == "image/jpeg")
            #expect((image["data"] as? String).flatMap { Data(base64Encoded: $0) }.map { $0.starts(with: [0xFF, 0xD8]) } == true,
                    "The photo goes as base64 JPEG")

            // The receipt: fences stripped; no printed total, so the lines' sum in pence (the saving comes off); a line
            // with no price is dropped; a missing unit price is the total over the quantity (default 1).
            #expect(receipt.storeName == "Tesco" && receipt.paymentMethod == "Card")
            #expect(receipt.subtotal == 5.10 && receipt.tax == 0.50)
            #expect(receipt.total == 5.60)
            #expect(receipt.items.map(\.name) == ["Semi Skimmed Milk 4 Pints", "Bread", "Eggs 6 Pack", "Clubcard Saving"])
            #expect(receipt.items.map(\.quantity) == [2, 1, 3, 1])
            #expect(receipt.items.map(\.unitPrice) == [1.25, 1.10, 1.00, -1.00])
            #expect(receipt.items.map(\.totalPrice) == [2.50, 1.10, 3.00, -1.00])
            // Unsure lines (below 0.85) are flagged; a missing confidence reads 0.9.
            #expect(receipt.items.map(\.confidence) == [0.95, 0.9, 0.5, 1])
            #expect(receipt.items.map(\.needsReview) == [false, false, true, false])
            #expect(receipt.items.map(\.normalizedName).first == "semi skimmed milk")
            let day = Calendar.current.dateComponents([.year, .month, .day], from: receipt.receiptDate)
            #expect(day.year == 2026 && day.month == 11 && day.day == 1)
        }
    }

    @Test func aReplyWithoutAFinishedTextBlockThrowsResponseParsingFailed() async throws {
        try await withPersonalKey {
            let text = ["type": "text", "text": #"{"storeName": "Tesco", "total": 1.50, "items": []}"#]
            let unreadable: [(String, Data)] = [
                ("an empty reply", Data()),
                ("not JSON", Data("<html>".utf8)),
                ("cut off at max_tokens", try JSONSerialization.data(withJSONObject: reply([text], stop: "max_tokens"))),
                ("only thinking", try JSONSerialization.data(withJSONObject: reply([["type": "thinking", "thinking": "…"]]))),
                ("no content", try JSONSerialization.data(withJSONObject: ["stop_reason": "end_turn"])),
            ]
            for (label, data) in unreadable {
                ClaudeStub.answer(200, data)
                do {
                    _ = try await ClaudeReceiptService.parse(image: photo())
                    Issue.record("\(label) must throw")
                } catch ClaudeReceiptError.responseParsingFailed {
                    // "Could not read the API response structure." The scanner falls back to on-device OCR.
                } catch {
                    Issue.record("\(label): expected responseParsingFailed, got \(error)")
                }
            }
            // A finished text block that isn't a receipt's JSON.
            ClaudeStub.answer(200, json: reply([["type": "text", "text": "Sorry, I can't read this receipt."]]))
            do {
                _ = try await ClaudeReceiptService.parse(image: photo())
                Issue.record("Prose must throw")
            } catch ClaudeReceiptError.jsonParseFailed {
            } catch {
                Issue.record("Expected jsonParseFailed, got \(error)")
            }
            // The control: the same text block, finished, reads.
            ClaudeStub.answer(200, json: reply([text]))
            let receipt = try await ClaudeReceiptService.parse(image: photo())
            #expect(receipt.total == 1.50 && receipt.items.isEmpty)
            #expect(ClaudeStub.requests.count == unreadable.count + 2)
        }
    }

    @Test func refusalsKeepTheirStatusAndBody() async throws {
        try await withPersonalKey {
            for (status, description) in [(401, "Invalid API key (401). Check Settings → Receipt AI."),
                                          (429, "Rate limited (429). Please wait a moment and try again."),
                                          (529, "API error 529. Check your key and connection.")] {
                ClaudeStub.answer(status, Data(#"{"type":"error"}"#.utf8))
                do {
                    _ = try await ClaudeReceiptService.parse(image: photo())
                    Issue.record("\(status) must throw")
                } catch let ClaudeReceiptError.apiError(code, body) {
                    #expect(code == status && body == #"{"type":"error"}"#)
                    #expect(ClaudeReceiptError.apiError(statusCode: code, body: body).errorDescription == description)
                } catch {
                    Issue.record("\(status): expected apiError, got \(error)")
                }
            }
        }
    }

    @Test func noKeyAndSignedOutAsksNothing() async throws {
        try await withPersonalKey(nil) {
            do {
                _ = try await ClaudeReceiptService.parse(image: photo())
                Issue.record("No key must throw")
            } catch ClaudeReceiptError.noAPIKey {
            } catch {
                Issue.record("Expected noAPIKey, got \(error)")
            }
            #expect(ClaudeStub.requests.isEmpty && !ClaudeReceiptService.isConfigured)
        }
    }
}
#endif

//
//  RecipeImportSSRFTests.swift
//  ClearlistTests
//
//  Resolved-IP checks, redirect re-validation, the streaming 5 MB cap, and the
//  preview-image URL gate. DNS and HTTP are stubbed; nothing reaches the network.
//

import Foundation
import Testing
@testable import Clearlist

/// Maps names to addresses. Unknown names fail closed.
nonisolated final class StubRecipeResolver: RecipeHostResolving, @unchecked Sendable {
    private let lock = NSLock()
    private var table: [String: [[UInt8]]]
    private(set) var lookups: [String] = []

    init(_ table: [String: [[UInt8]]]) { self.table = table }

    func resolve(_ host: String) throws -> [[UInt8]] {
        lock.lock(); defer { lock.unlock() }
        lookups.append(host)
        guard let addresses = table[host.lowercased()] ?? table[host] else {
            throw RecipeHostResolutionError.failed
        }
        return addresses
    }
}

/// Every name is a public address (8.8.8.8), so hostname tests stay off the network.
nonisolated struct PublicRecipeResolver: RecipeHostResolving {
    func resolve(_ host: String) throws -> [[UInt8]] { [[8, 8, 8, 8]] }
}

nonisolated final class RecipeStubProtocol: URLProtocol {
    struct Reply {
        var status = 200
        var headers: [String: String] = [:]
        var chunks: [Data] = []
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var replies: [String: Reply] = [:]
    nonisolated(unsafe) private static var seen: [String] = []
    private let stateLock = NSLock()
    private var stopped = false

    static func reset(_ table: [String: Reply]) {
        lock.lock(); defer { lock.unlock() }
        replies = table
        seen = []
    }

    static var requested: [String] { lock.lock(); defer { lock.unlock() }; return seen }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func stopLoading() {
        stateLock.lock()
        stopped = true
        stateLock.unlock()
    }

    private var isStopped: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return stopped
    }

    override func startLoading() {
        guard let url = request.url else { return }
        Self.lock.lock()
        Self.seen.append(url.absoluteString)
        let reply = Self.replies[url.absoluteString] ?? Self.replies[url.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))]
        Self.lock.unlock()
        guard !isStopped else { return }
        guard let reply, let response = HTTPURLResponse(url: url, statusCode: reply.status, httpVersion: "HTTP/1.1",
                                                        headerFields: reply.headers) else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotFindHost))
            return
        }
        // 3xx + Location must go through wasRedirectedTo so URLSession invokes
        // willPerformHTTPRedirection. didReceive on a 3xx never does.
        if [301, 302, 303, 307, 308].contains(reply.status),
           let location = reply.headers["Location"] ?? reply.headers["location"],
           let nextURL = URL(string: location, relativeTo: url)?.absoluteURL {
            var nextRequest = request
            nextRequest.url = nextURL
            guard !isStopped else { return }
            client?.urlProtocol(self, wasRedirectedTo: nextRequest, redirectResponse: response)
            return
        }
        guard !isStopped else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        for chunk in reply.chunks {
            guard !isStopped else { return }
            client?.urlProtocol(self, didLoad: chunk)
        }
        guard !isStopped else { return }
        client?.urlProtocolDidFinishLoading(self)
    }
}

@Suite(.serialized) struct RecipeImportSSRFTests {
    private let recipeHTML = """
    <script type="application/ld+json">{"@type":"Recipe","name":"Soup","recipeIngredient":["1 onion"]}</script>
    """

    private func stubbedConfiguration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [RecipeStubProtocol.self]
        return configuration
    }

    private func ipv4(_ host: String) throws -> [UInt8] {
        try #require(PublicAddress.literal(host)?.first)
    }

    // MARK: DNS resolution

    @Test func aPublicNameResolvingToAPrivateAddressIsRefusedBeforeAnyRequest() async throws {
        RecipeStubProtocol.reset([:])
        let resolver = StubRecipeResolver(["recipes.example": [try ipv4("10.0.0.5")]])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: "https://recipes.example/r", resolver: resolver, configuration: stubbedConfiguration())
            Issue.record("a name that resolves to a private address must be refused")
        } catch RecipeImportError.invalidURL {
        }
        #expect(RecipeStubProtocol.requested.isEmpty)
        #expect(resolver.lookups == ["recipes.example"])
    }

    @Test func mixedPublicAndPrivateResolutionFailsClosed() async throws {
        RecipeStubProtocol.reset([:])
        let resolver = StubRecipeResolver([
            "recipes.example": [try ipv4("8.8.8.8"), try ipv4("127.0.0.1")],
        ])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: "https://recipes.example/r", resolver: resolver, configuration: stubbedConfiguration())
            Issue.record("mixed public and private answers must be refused")
        } catch RecipeImportError.invalidURL {
        }
        #expect(RecipeStubProtocol.requested.isEmpty)
    }

    @Test func emptyResolutionFailsClosed() async throws {
        RecipeStubProtocol.reset([:])
        let resolver = StubRecipeResolver(["recipes.example": []])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: "https://recipes.example/r", resolver: resolver, configuration: stubbedConfiguration())
            Issue.record("an empty DNS answer must be refused")
        } catch RecipeImportError.invalidURL {
        }
        #expect(RecipeStubProtocol.requested.isEmpty)
    }

    @Test func dnsFailureFailsClosed() async {
        RecipeStubProtocol.reset([:])
        let resolver = StubRecipeResolver([:])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: "https://recipes.example/r", resolver: resolver, configuration: stubbedConfiguration())
            Issue.record("a failed lookup must be refused")
        } catch RecipeImportError.invalidURL {
        } catch {
            Issue.record("\(error)")
        }
        #expect(RecipeStubProtocol.requested.isEmpty)
    }

    @Test func aPublicNameResolvingToAPublicAddressIsFetched() async throws {
        let page = "https://recipes.example/r"
        RecipeStubProtocol.reset([page: .init(chunks: [Data(recipeHTML.utf8)])])
        let resolver = StubRecipeResolver(["recipes.example": [try ipv4("8.8.8.8")]])
        let recipe = try await RecipeImportService.importRecipe(
            from: page, resolver: resolver, configuration: stubbedConfiguration())
        #expect(recipe.name == "Soup")
        #expect(RecipeStubProtocol.requested == [page])
    }

    // MARK: Redirects

    @Test func aRedirectToALiteralPrivateIPIsNotFollowed() async throws {
        let origin = "https://8.8.8.8/r"
        let blocked = "https://127.0.0.1/admin"
        RecipeStubProtocol.reset([
            origin: .init(status: 302, headers: ["Location": blocked], chunks: [Data(recipeHTML.utf8)]),
            blocked: .init(chunks: [Data(recipeHTML.utf8)]),
        ])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: origin, resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
            Issue.record("a 302 to a private IP must not import the redirect body")
        } catch RecipeImportError.invalidURL {
        }
        #expect(RecipeStubProtocol.requested == [origin])
        #expect(!RecipeStubProtocol.requested.contains(blocked))
    }

    @Test func aRedirectToAPublicNameResolvingToAPrivateIPIsNotFollowed() async throws {
        let origin = "https://8.8.8.8/r"
        let blocked = "https://intranet.example/admin"
        RecipeStubProtocol.reset([
            origin: .init(status: 302, headers: ["Location": blocked], chunks: [Data(recipeHTML.utf8)]),
            blocked: .init(chunks: [Data(recipeHTML.utf8)]),
        ])
        let resolver = StubRecipeResolver(["intranet.example": [try ipv4("192.168.1.1")]])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: origin, resolver: resolver, configuration: stubbedConfiguration())
            Issue.record("a 302 to a name that resolves privately must not import the redirect body")
        } catch RecipeImportError.invalidURL {
        }
        #expect(!RecipeStubProtocol.requested.contains(blocked))
        #expect(resolver.lookups.contains("intranet.example"))
    }

    @Test func aRedirectToANonHTTPSchemeIsNotFollowed() async throws {
        let origin = "https://8.8.8.8/r"
        RecipeStubProtocol.reset([
            origin: .init(status: 302, headers: ["Location": "ftp://8.8.8.8/recipe"], chunks: [Data(recipeHTML.utf8)]),
        ])
        do {
            _ = try await RecipeImportService.importRecipe(
                from: origin, resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
            Issue.record("a 302 to a non-HTTP scheme must not import the redirect body")
        } catch RecipeImportError.invalidURL {
        }
        #expect(RecipeStubProtocol.requested == [origin])
    }

    @Test func theRedirectGuardStopsAtTheLimitWithoutFollowingFurther() throws {
        let redirectGuard = RecipeRedirectGuard(resolver: PublicRecipeResolver(), maxRedirects: 2)
        let origin = try #require(URL(string: "https://8.8.8.8/h0"))
        for hop in 1...2 {
            let next = try #require(URL(string: "https://8.8.8.8/h\(hop)"))
            let response = try #require(HTTPURLResponse(url: origin, statusCode: 302, httpVersion: nil,
                                                        headerFields: ["Location": next.absoluteString]))
            #expect(redirectGuard.allowedRedirect(from: response, newRequest: URLRequest(url: next)) != nil)
        }
        let blocked = try #require(URL(string: "https://8.8.8.8/h3"))
        let response = try #require(HTTPURLResponse(url: origin, statusCode: 302, httpVersion: nil,
                                                    headerFields: ["Location": blocked.absoluteString]))
        #expect(redirectGuard.allowedRedirect(from: response, newRequest: URLRequest(url: blocked)) == nil)
        #expect(redirectGuard.redirectOutcome.exceeded)
    }

    @Test func exceedingTheRedirectLimitIsRejected() async throws {
        var table: [String: RecipeStubProtocol.Reply] = [:]
        for hop in 0...RecipeImportService.maxRedirects {
            let url = "https://8.8.8.8/h\(hop)"
            table[url] = .init(status: 302, headers: ["Location": "https://8.8.8.8/h\(hop + 1)"], chunks: [Data("moved".utf8)])
        }
        RecipeStubProtocol.reset(table)
        do {
            _ = try await RecipeImportService.importRecipe(
                from: "https://8.8.8.8/h0", resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
            Issue.record("too many redirects must fail")
        } catch RecipeImportError.fetchFailed {
        } catch {
            Issue.record("\(error)")
        }
        #expect(!RecipeStubProtocol.requested.contains("https://8.8.8.8/h\(RecipeImportService.maxRedirects + 1)"))
        #expect(RecipeStubProtocol.requested.count <= RecipeImportService.maxRedirects + 1)
    }

    @Test func aRelativeRedirectToAPublicPathIsFollowed() async throws {
        RecipeStubProtocol.reset([
            "https://8.8.8.8/r": .init(status: 302, headers: ["Location": "/soup"], chunks: [Data("moved".utf8)]),
            "https://8.8.8.8/soup": .init(chunks: [Data(recipeHTML.utf8)]),
        ])
        let recipe = try await RecipeImportService.importRecipe(
            from: "https://8.8.8.8/r", resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
        #expect(recipe.name == "Soup")
        #expect(RecipeStubProtocol.requested.contains("https://8.8.8.8/soup"))
    }

    // MARK: Streaming 5 MB cap

    @Test func aDeclaredContentLengthOverFiveMegabytesIsRefusedBeforeBuffering() async throws {
        let url = URL(string: "https://8.8.8.8/big")!
        let over = RecipeImportService.maxResponseBytes + 1
        RecipeStubProtocol.reset([
            url.absoluteString: .init(headers: ["Content-Length": "\(over)"], chunks: [Data(repeating: 0x61, count: 64)]),
        ])
        let fetcher = RecipePageFetcher(resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
        do {
            _ = try await fetcher.fetch(url)
            Issue.record("Content-Length over 5 MB must be refused")
        } catch RecipeImportError.parsingFailed {
        }
        #expect(fetcher.peakBufferedBytes <= RecipeImportService.maxResponseBytes)
        #expect(fetcher.peakBufferedBytes == 0)
    }

    @Test func aChunkedStreamOverFiveMegabytesAbortsBeforeBufferingPastTheCap() async throws {
        let url = URL(string: "https://8.8.8.8/chunked")!
        let chunk = Data(repeating: 0x62, count: 64 * 1024)
        var chunks: [Data] = []
        var total = 0
        while total <= RecipeImportService.maxResponseBytes {
            chunks.append(chunk)
            total += chunk.count
        }
        RecipeStubProtocol.reset([url.absoluteString: .init(chunks: chunks)])
        let fetcher = RecipePageFetcher(resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
        do {
            _ = try await fetcher.fetch(url)
            Issue.record("a chunked body over 5 MB must be refused")
        } catch RecipeImportError.parsingFailed {
        }
        #expect(fetcher.peakBufferedBytes <= RecipeImportService.maxResponseBytes)
    }

    @Test func aBodyOfExactlyFiveMegabytesSucceeds() async throws {
        let url = URL(string: "https://8.8.8.8/exact")!
        let body = Data(repeating: 0x63, count: RecipeImportService.maxResponseBytes)
        RecipeStubProtocol.reset([
            url.absoluteString: .init(headers: ["Content-Length": "\(body.count)"], chunks: [body]),
        ])
        let fetcher = RecipePageFetcher(resolver: PublicRecipeResolver(), configuration: stubbedConfiguration())
        let data = try await fetcher.fetch(url)
        #expect(data.count == RecipeImportService.maxResponseBytes)
        #expect(fetcher.peakBufferedBytes <= RecipeImportService.maxResponseBytes)
    }

    @Test func theBodyBufferNeverHoldsMoreThanTheCap() {
        var buffer = RecipeBodyBuffer(maxBytes: 8)
        #expect(buffer.append(Data(repeating: 1, count: 8)))
        #expect(!buffer.append(Data([2])))
        #expect(buffer.data.count == 8)
        #expect(buffer.peakCount == 8)
    }

    // MARK: Preview URL gate

    @Test func previewGateDropsNonPublicURLsAndKeepsPublicHTTPS() {
        let refused: [String?] = [
            nil, "", "not a url",
            "ftp://example.com/a.jpg", "file:///etc/passwd", "javascript:alert(1)",
            "https://localhost/a.jpg", "https://127.0.0.1/a.jpg", "https://10.0.0.1/a.jpg",
            "https://192.168.0.1/a.jpg", "https://169.254.169.254/a.jpg",
            "https://[::1]/a.jpg", "https://[::ffff:127.0.0.1]/a.jpg", "https://[::ffff:7f00:1]/a.jpg",
            "http://nas.local/a.jpg", "https://intranet/a.jpg", "https://printer.local/a.jpg",
            "https://localhost./x.png", "https://printer.local./x.png",
            "https://metadata.google.internal./x.png", "https://intranet./x.png",
        ]
        for raw in refused {
            #expect(RecipeImportService.previewImageURL(from: raw) == nil, "\(String(describing: raw))")
        }
        #expect(RecipeImportService.previewImageURL(from: "https://cdn.example.com/recipe.jpg")?.absoluteString
                == "https://cdn.example.com/recipe.jpg")
        #expect(RecipeImportService.previewImageURL(from: "http://cdn.example.com/recipe.jpg")?.scheme == "http")
        #expect(RecipeImportService.previewImageURL(from: "https://8.8.8.8/a.jpg") != nil)
    }
}

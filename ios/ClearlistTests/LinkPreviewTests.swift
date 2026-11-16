//
//  LinkPreviewTests.swift
//  ClearlistTests
//
//  Link previews (holiday plan M1): the Edge function's reply validated, the
//  in-memory and on-disk cache, de-duplicated loads, backoffs, the add bar's
//  bounded wait, and the first push of an item added from a link. The network
//  is a stub; the cache is a temporary folder.
//

import Foundation
import ImageIO
import SwiftData
import Testing
@testable import Clearlist

private let kettle = "https://example.com/kettle"
private let kettlePreview = LinkPreview(title: "Kettle 1.7L", imageURL: "https://media.example.com/k.jpg",
                                        price: .init(amountMinor: 2499, currency: "GBP"))

/// A controllable clock and a recording fetch.
@MainActor
private final class Stub {
    var now = Date(timeIntervalSince1970: 1_793_000_000)
    var outcomes: [LinkPreviewOutcome] = []
    var fallback: LinkPreviewOutcome = .preview(kettlePreview)
    var delay: Duration = .zero
    /// While set, every fetch waits for `release()`: a page that never answers.
    var holds = false
    private var held: [CheckedContinuation<Void, Never>] = []
    private(set) var fetched: [String] = []
    var signedIn = true

    func previews(directory: URL? = nil) -> LinkPreviews {
        LinkPreviews(fetch: { [self] link in
            fetched.append(link)
            let outcome = outcomes.isEmpty ? fallback : outcomes.removeFirst()
            if holds { await withCheckedContinuation { held.append($0) } }
            if delay > .zero { try? await Task.sleep(for: delay) }
            return outcome
        }, isSignedIn: { [self] in signedIn }, directory: directory, now: { [self] in now })
    }

    func release() {
        holds = false
        for fetch in held { fetch.resume() }
        held.removeAll()
    }
}

private func temporaryDirectory() throws -> URL {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("link-previews-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    return url
}

private func json(_ object: Any) -> Data {
    (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
}

@MainActor
@Suite struct LinkPreviewTests {

    // MARK: Replies

    @Test func repliesDecodeAndBadFieldsAreDropped() {
        let icon = Data([0x89, 0x50, 0x4E, 0x47, 1, 2, 3]).base64EncodedString()
        let full = LinkPreviews.outcome(status: 200, data: json([
            "title": "  Le Creuset Casserole ", "imageURL": "https://Media.Example.com/p/123.jpg",
            "price": ["amountMinor": 23900, "currency": "GBP"], "icon": ["mimeType": "image/png", "base64": icon],
        ]))
        #expect(full == .preview(LinkPreview(title: "Le Creuset Casserole", imageURL: "https://media.example.com/p/123.jpg",
                                             price: .init(amountMinor: 23900, currency: "GBP"),
                                             icon: .init(mimeType: "image/png", base64: icon))))
        // Each bad field is dropped on its own; the title is kept.
        let tooBig = Data(count: 32 * 1024 + 1).base64EncodedString()
        let bad: [[String: Any]] = [
            ["imageURL": "http://media.example.com/p.jpg"], ["imageURL": "https://localhost/p.jpg"], ["imageURL": 7],
            ["price": ["amountMinor": 0, "currency": "GBP"]], ["price": ["amountMinor": 10_000_000_000, "currency": "GBP"]],
            ["price": ["amountMinor": 12.5, "currency": "GBP"]], ["price": ["amountMinor": 1299, "currency": "gbp"]],
            ["price": ["amountMinor": 1299, "currency": "POUND"]], ["price": ["amountMinor": true, "currency": "GBP"]],
            ["icon": ["mimeType": "image/svg+xml", "base64": icon]], ["icon": ["mimeType": "image/png", "base64": tooBig]],
            ["icon": ["mimeType": "image/png", "base64": "not base64!"]],
        ]
        for fields in bad {
            let reply = fields.merging(["title": "Kettle"]) { first, _ in first }
            #expect(LinkPreviews.outcome(status: 200, data: json(reply)) == .preview(LinkPreview(title: "Kettle")), "\(fields)")
        }
        #expect(LinkPreviews.outcome(status: 200, data: json(["price": ["amountMinor": 9_999_999_999, "currency": "JPY"],
                                                              "title": "Car"]))
                == .preview(LinkPreview(title: "Car", price: .init(amountMinor: 9_999_999_999, currency: "JPY"))))
        // No usable title, or not a preview at all: unavailable.
        for reply in [json(["title": " \n "]), json(["imageURL": "https://example.com/p.jpg"]), json(["title": 3]),
                      Data("<html>".utf8), Data()] {
            #expect(LinkPreviews.outcome(status: 200, data: reply) == .unavailable)
        }
        // Rate limits carry their wait; every other status is unavailable.
        #expect(LinkPreviews.outcome(status: 429, data: json(["error": "Too many", "code": "rate_limited", "retryAfter": 120]))
                == .retryAfter(120))
        #expect(LinkPreviews.outcome(status: 429, data: json(["error": "Too many", "code": "rate_limited"])) == .unavailable)
        for status in [401, 403, 422, 500, 502, 504] {
            #expect(LinkPreviews.outcome(status: status, data: json(["error": "x", "code": "no_preview"])) == .unavailable)
        }
        // The JSON is the cache's, and the wire's: absent fields are left out.
        let encoded = (try? JSONSerialization.jsonObject(with: JSONEncoder().encode(LinkPreview(title: "Kettle")))) as? [String: Any]
        #expect(encoded.map { Set($0.keys) } == ["title"])
    }

    // MARK: Loading

    @Test func rateLimitAndFailuresBackOff() async {
        let stub = Stub()
        let previews = stub.previews()
        // Unavailable: an hour for that link.
        stub.outcomes = [.unavailable]
        #expect(await previews.load(kettle).value == nil)
        #expect(await previews.load(kettle).value == nil)
        stub.now += 59 * 60
        #expect(await previews.load(kettle).value == nil)
        #expect(stub.fetched == [kettle])
        stub.now += 2 * 60
        #expect(await previews.load(kettle).value == kettlePreview)
        #expect(stub.fetched == [kettle, kettle])

        // Offline: five minutes.
        let toaster = "https://example.com/toaster"
        stub.outcomes = [.offline]
        #expect(await previews.load(toaster).value == nil)
        stub.now += 4 * 60
        #expect(await previews.load(toaster).value == nil)
        #expect(stub.fetched.count == 3)
        stub.now += 2 * 60
        #expect(await previews.load(toaster).value == kettlePreview)
        #expect(stub.fetched.count == 4)

        // Rate limited: every link waits at least a minute (here the server's 10 s).
        let mug = "https://example.com/mug", cup = "https://example.com/cup"
        stub.outcomes = [.retryAfter(10)]
        #expect(await previews.load(mug).value == nil)
        stub.now += 30
        #expect(await previews.load(cup).value == nil)
        #expect(await previews.load(mug).value == nil)
        #expect(stub.fetched.count == 5)
        stub.now += 31
        #expect(await previews.load(cup).value == kettlePreview)
        #expect(stub.fetched.count == 6)
        // A longer wait is kept as given.
        stub.outcomes = [.retryAfter(600)]
        #expect(await previews.load(mug).value == nil)
        stub.now += 599
        #expect(await previews.load(mug).value == nil)
        stub.now += 2
        #expect(await previews.load(mug).value == kettlePreview)
        #expect(stub.fetched.count == 8)
        // A stored preview is answered with no network.
        #expect(await previews.load(cup).value == kettlePreview)
        #expect(stub.fetched.count == 8)
        #expect(previews.previews[cup] == kettlePreview)
    }

    @Test func signedOutDevicesNeverAskForPreviews() async throws {
        let stub = Stub()
        stub.signedIn = false
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let previews = stub.previews(directory: directory)
        #expect(await previews.load(kettle).value == nil)
        #expect(await previews.within(kettle, limit: .seconds(3)) == nil)
        // What this device already has still shows.
        let mug = "https://example.com/mug"
        LinkPreviewCache.write(.init(link: mug, fetchedAt: stub.now, preview: kettlePreview), in: directory)
        #expect(await previews.load(mug).value == kettlePreview)
        #expect(stub.fetched.isEmpty)
    }

    @Test(.timeLimit(.minutes(1))) func withinReturnsNilAtTheLimitAndTheLoadStillCompletes() async {
        let stub = Stub()
        // The page answers only once released, so the wait can only end at its limit
        // (no wall-clock threshold: tests run in parallel).
        stub.holds = true
        let previews = stub.previews()
        #expect(await previews.within(kettle, limit: .milliseconds(50)) == nil)
        #expect(previews.previews[kettle] == nil)
        #expect(stub.fetched == [kettle])
        // The load kept running: the same request answers, and it's stored.
        stub.release()
        #expect(await previews.load(kettle).value == kettlePreview)
        #expect(previews.previews[kettle] == kettlePreview)
        #expect(stub.fetched == [kettle])
        // Once stored, the wait answers at once.
        #expect(await previews.within(kettle, limit: .milliseconds(50)) == kettlePreview)
        #expect(stub.fetched == [kettle])
    }

    @Test func aQuickFailureEndsTheWaitAtOnce() async {
        let stub = Stub()
        stub.outcomes = [.unavailable]
        let previews = stub.previews()
        // A minute's limit: answering well before it means the failure ended the
        // wait (generous, as tests share the main actor in parallel).
        let clock = ContinuousClock()
        let started = clock.now
        #expect(await previews.within(kettle, limit: .seconds(60)) == nil)
        #expect(clock.now - started < .seconds(30))
        #expect(stub.fetched == [kettle])
        // A quick preview ends it at once too.
        let started2 = clock.now
        #expect(await previews.within("https://example.com/mug", limit: .seconds(60)) == kettlePreview)
        #expect(clock.now - started2 < .seconds(30))
    }

    @Test func concurrentLoadsOfOneLinkFetchOnce() async {
        let stub = Stub()
        stub.delay = .milliseconds(50)
        let previews = stub.previews()
        let first = previews.load(kettle), second = previews.load(kettle)
        // A long limit: parallel tests can keep the main actor busy for seconds.
        async let waited = previews.within(kettle, limit: .seconds(60))
        #expect(await first.value == kettlePreview)
        #expect(await second.value == kettlePreview)
        #expect(await waited == kettlePreview)
        #expect(stub.fetched == [kettle])
        // Another link is its own request.
        #expect(await previews.load("https://example.com/mug").value == kettlePreview)
        #expect(stub.fetched == [kettle, "https://example.com/mug"])
    }

    // MARK: Cache files

    @Test func cacheRoundTripsAndPrunesTheOldest() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        // The file name is the link's SHA-256 in lowercase hex (the same on Android).
        #expect(LinkPreviewCache.key("https://example.com/") == "0f115db062b7c0dd030b16878c99dea5c354b49dc37b38eb8846179c7783e9d7")
        let fetched = Date(timeIntervalSince1970: 1_793_000_000)
        let entry = LinkPreviewCache.Entry(link: kettle, fetchedAt: fetched, preview: kettlePreview)
        LinkPreviewCache.write(entry, in: directory)
        #expect(LinkPreviewCache.read(kettle, in: directory) == entry)
        #expect(LinkPreviewCache.read("https://example.com/other", in: directory) == nil)
        // The format: {"v":1,"link","fetchedAt" (epoch s),"preview"}, absent fields left out.
        let file = try Data(contentsOf: directory.appendingPathComponent(LinkPreviewCache.key(kettle) + ".json"))
        let object = try #require(try JSONSerialization.jsonObject(with: file) as? [String: Any])
        #expect(Set(object.keys) == ["v", "link", "fetchedAt", "preview"])
        #expect(object["v"] as? Int == 1 && object["fetchedAt"] as? Int == 1_793_000_000 && object["link"] as? String == kettle)
        #expect((object["preview"] as? [String: Any]).map { Set($0.keys) } == ["title", "imageURL", "price"])

        // Previews written by one run are read by the next, from the disk only.
        let stub = Stub()
        stub.now = fetched
        let mug = "https://example.com/mug"
        #expect(await stub.previews(directory: directory).load(mug).value == kettlePreview)
        stub.signedIn = false
        let next = stub.previews(directory: directory)
        await next.prime([kettle, mug, "https://example.com/none"])
        #expect(next.previews == [kettle: kettlePreview, mug: kettlePreview])
        #expect(stub.fetched == [mug])

        // At most 300 files: the oldest by fetchedAt go first.
        for index in 0..<301 {
            let link = "https://example.com/item/\(index)"
            LinkPreviewCache.write(.init(link: link, fetchedAt: fetched.addingTimeInterval(TimeInterval(index + 1)),
                                         preview: LinkPreview(title: "Item \(index)")), in: directory)
        }
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }
        #expect(files.count == LinkPreviewCache.maxEntries)
        #expect(LinkPreviewCache.read(kettle, in: directory) == nil)
        #expect(LinkPreviewCache.read(mug, in: directory) == nil)
        #expect(LinkPreviewCache.read("https://example.com/item/0", in: directory) == nil)
        #expect(LinkPreviewCache.read("https://example.com/item/1", in: directory)?.preview.title == "Item 1")
        #expect(LinkPreviewCache.read("https://example.com/item/300", in: directory)?.preview.title == "Item 300")
    }

    @Test func staleEntriesShowAndRefresh() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let stub = Stub()
        let stale = LinkPreview(title: "Kettle (old)")
        LinkPreviewCache.write(.init(link: kettle, fetchedAt: stub.now.addingTimeInterval(-8 * 24 * 60 * 60), preview: stale),
                               in: directory)
        stub.delay = .milliseconds(20)
        let previews = stub.previews(directory: directory)
        await previews.prime([kettle])
        #expect(previews.previews[kettle] == stale)
        #expect(stub.fetched.isEmpty)
        // Shown at once, and refreshed in the background.
        #expect(await previews.load(kettle).value == stale)
        for _ in 0..<200 where previews.previews[kettle] == stale {
            try await Task.sleep(for: .milliseconds(10))
        }
        #expect(previews.previews[kettle] == kettlePreview)
        #expect(stub.fetched == [kettle])
        // Fresh now: no more requests.
        #expect(await previews.load(kettle).value == kettlePreview)
        #expect(stub.fetched == [kettle])
        // Six days old is still fresh.
        let mug = "https://example.com/mug"
        LinkPreviewCache.write(.init(link: mug, fetchedAt: stub.now.addingTimeInterval(-6 * 24 * 60 * 60), preview: stale),
                               in: directory)
        #expect(await previews.load(mug).value == stale)
        #expect(stub.fetched == [kettle])
    }

    // MARK: Adding an item from a link

    @Test func insertedLinksArePushedWithTheFirstRow() throws {
        let container = try ModelContainer(
            for: ClearList.self, UserCustomItem.self, PurchaseHistory.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        let list = ClearList(name: "Wedding gifts")
        context.insert(list)
        let item = try #require(ListDetailView.insertItem(named: "example.com", into: list, link: kettle,
                                                          smartSuggestions: false, learnsCustomItem: false, in: context))
        #expect(item.link == kettle)
        // The insert (no baseline) carries the link in its full row.
        var journal = OfflineItemJournal()
        journal.record(itemID: item.id, listID: list.id, fields: SyncedItemFields(item), baseline: nil)
        let stored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        let entry = try #require(stored.entries[item.id.uuidString])
        #expect(entry.baseline == nil)
        #expect(entry.fields.fullBodyFields["link"] as? String == kettle)
        let row = ItemAttribution.firstPushRow(item, listID: list.id, userID: "user-1", adderName: nil)
        #expect(row["link"] as? String == kettle)
        // Without a link, nothing is added to the row.
        let plain = try #require(ListDetailView.insertItem(named: "Card", into: list, smartSuggestions: false,
                                                           learnsCustomItem: false, in: context))
        #expect(plain.link == nil)
        #expect(!SupabaseRows.item(plain, listID: list.id, userID: nil).keys.contains("link"))
        // Page titles and hosts stay out of "Your Items".
        #expect(((try? context.fetch(FetchDescriptor<UserCustomItem>())) ?? []).isEmpty)
        _ = container
    }

    // MARK: Pictures

    @Test func previewPicturesLoadOnlyFromPublicHttpsLinks() async {
        #expect(PublicRedirectGuard.allows(URL(string: "https://media.example.com/p.jpg")))
        #expect(!PublicRedirectGuard.allows(URL(string: "http://media.example.com/p.jpg")))
        #expect(!PublicRedirectGuard.allows(URL(string: "https://169.254.169.254/latest")))
        #expect(!PublicRedirectGuard.allows(URL(string: "https://printer.local/p.jpg")))
        #expect(!PublicRedirectGuard.allows(nil))
        #expect(LinkImageLoader.isAllowedImage(mimeType: "image/jpeg"))
        #expect(LinkImageLoader.isAllowedImage(mimeType: "IMAGE/PNG"))
        #expect(!LinkImageLoader.isAllowedImage(mimeType: "image/svg+xml"))
        #expect(!LinkImageLoader.isAllowedImage(mimeType: "text/html"))
        #expect(!LinkImageLoader.isAllowedImage(mimeType: nil))
        // Refused before any request.
        #expect(await LinkImageLoader.data(for: "http://media.example.com/p.jpg") == nil)
        #expect(await LinkImageLoader.data(for: "https://localhost/p.jpg") == nil)
    }

    /// A solid grey PNG, `side` pixels square.
    private func png(side: Int) throws -> Data {
        let context = try #require(CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0,
                                             space: CGColorSpaceCreateDeviceGray(),
                                             bitmapInfo: CGImageAlphaInfo.none.rawValue))
        context.setFillColor(gray: 0.5, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: side, height: side))
        let data = NSMutableData()
        let destination = try #require(CGImageDestinationCreateWithData(data, "public.png" as CFString, 1, nil))
        CGImageDestinationAddImage(destination, try #require(context.makeImage()), nil)
        #expect(CGImageDestinationFinalize(destination))
        return data as Data
    }

    @Test func aHugePictureIsDecodedAtTheCardSizeNotItsOwn() throws {
        let huge = try png(side: 6000)
        let card = try #require(ImageDownsampler.thumbnail(huge, maxPixelSize: ImageDownsampler.cardPixels))
        #expect(max(card.width, card.height) == ImageDownsampler.cardPixels)
        let icon = try #require(ImageDownsampler.thumbnail(huge, maxPixelSize: ImageDownsampler.iconPixels))
        #expect(max(icon.width, icon.height) == ImageDownsampler.iconPixels)
        // A small picture is never enlarged; garbage is no image.
        let small = try #require(ImageDownsampler.thumbnail(try png(side: 40), maxPixelSize: ImageDownsampler.cardPixels))
        #expect(small.width == 40)
        #expect(ImageDownsampler.thumbnail(Data("not an image".utf8), maxPixelSize: 100) == nil)
    }

    #if DEBUG && canImport(UIKit)
    @Test func aKnownPictureLoadsWithNoNetworkAndDownsampled() async throws {
        let url = "https://media.example.com/big.png"
        LinkImageLoader.seed(try png(side: 3000), for: url)
        let image = try #require(await LinkImageLoader.image(for: url))
        #expect(max(image.width, image.height) == ImageDownsampler.cardPixels)
    }
    #endif

    // MARK: Safety

    @Test func aLateTitleNeverRenamesOnAGoneOrReadOnlyList() {
        #expect(LinkItemNaming.mayApplyLateName(listAvailable: true, isViewer: false))
        #expect(!LinkItemNaming.mayApplyLateName(listAvailable: false, isViewer: false))
        #expect(!LinkItemNaming.mayApplyLateName(listAvailable: true, isViewer: true))
    }

    @Test func theRenameToastSaysWhereTheNameCameFromAndStaysSixSecondsLongerWithVoiceOver() {
        #expect(LinkItemNaming.toastText == "Named from the link")
        #expect(LinkItemNaming.toastSeconds(voiceOver: false) == 6)
        #expect(LinkItemNaming.toastSeconds(voiceOver: true) > 6)
    }

    @Test func onlyAValidHttpsLinkOpens() {
        #expect(LinkURL.openURL("https://www.example.com/kettle")?.absoluteString == "https://www.example.com/kettle")
        #expect(LinkURL.openURL("http://example.com/") == nil)
        #expect(LinkURL.openURL("javascript:alert(1)") == nil)
        #expect(LinkURL.openURL("https://127.0.0.0x1/") == nil)
        #expect(LinkURL.openURL("https://localhost/") == nil)
        #expect(LinkURL.openURL("not a link") == nil)
    }
}

// MARK: - The picture loader's limits (IOS-T35)

/// Answers every request from a table keyed by URL; a URL not in the table fails, so nothing reaches a server.
private final class ImageStub: URLProtocol, @unchecked Sendable {
    struct Reply {
        var status = 200
        var headers: [String: String] = [:]
        var chunks: [Data] = []
    }

    nonisolated(unsafe) static var replies: [String: Reply] = [:]
    nonisolated(unsafe) static var requested: [String] = []
    private static let lock = NSLock()

    static func reset(_ table: [String: Reply]) {
        lock.lock(); defer { lock.unlock() }
        replies = table
        requested = []
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        Self.lock.lock()
        Self.requested.append(url.absoluteString)
        let reply = Self.replies[url.absoluteString]
        Self.lock.unlock()
        guard let reply, let response = HTTPURLResponse(url: url, statusCode: reply.status, httpVersion: "HTTP/1.1",
                                                        headerFields: reply.headers) else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotFindHost))
            return
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        for chunk in reply.chunks { client?.urlProtocol(self, didLoad: chunk) }
        client?.urlProtocolDidFinishLoading(self)
    }
}

@Suite(.serialized) struct LinkImageLoaderLimitTests {
    private static func stubbedSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ImageStub.self]
        return URLSession(configuration: configuration, delegate: PublicRedirectGuard(), delegateQueue: nil)
    }

    /// Runs `body` with the loader's session replaced by the stub, then puts the real one back.
    private func withStub(_ table: [String: ImageStub.Reply], _ body: () async throws -> Void) async rethrows {
        let original = LinkImageLoader.session
        LinkImageLoader.session = Self.stubbedSession()
        ImageStub.reset(table)
        defer { LinkImageLoader.session = original }
        try await body()
    }

    private let png = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A] + Array(repeating: 7, count: 64))

    private func image(_ bytes: Data, type: String = "image/png", declared: Int? = nil, status: Int = 200) -> ImageStub.Reply {
        var headers = ["Content-Type": type]
        if let declared { headers["Content-Length"] = "\(declared)" }
        return .init(status: status, headers: headers, chunks: [bytes])
    }

    @Test func anImageWithinTheLimitLoads() async {
        let url = "https://media.example.com/ok-\(UUID().uuidString).png"
        await withStub([url: image(png, declared: png.count)]) {
            #expect(await LinkImageLoader.data(for: url) == png)
            // Kept in memory: a second ask makes no request.
            #expect(await LinkImageLoader.data(for: url) == png)
            #expect(ImageStub.requested == [url])
        }
    }

    @Test func aPictureOverTheLimitIsRefusedWhetherDeclaredOrNot() async {
        let declared = "https://media.example.com/declared-\(UUID().uuidString).png"
        let streamed = "https://media.example.com/streamed-\(UUID().uuidString).png"
        let exact = "https://media.example.com/exact-\(UUID().uuidString).png"
        let big = Data(repeating: 1, count: LinkImageLoader.maxBytes + 1)
        await withStub([
            // The header owns up to it: refused before any byte is read.
            declared: image(Data([1, 2, 3]), declared: LinkImageLoader.maxBytes + 1),
            // No Content-Length (or a lie): refused once the bytes pass the limit.
            streamed: image(big),
            exact: image(Data(repeating: 1, count: LinkImageLoader.maxBytes)),
        ]) {
            #expect(await LinkImageLoader.data(for: declared) == nil)
            #expect(await LinkImageLoader.data(for: streamed) == nil)
            #expect(await LinkImageLoader.data(for: exact)?.count == LinkImageLoader.maxBytes, "the limit itself is allowed")
        }
    }

    @Test func aReplyThatIsNotABitmapImageIsRefused() async {
        let tag = UUID().uuidString
        let table: [String: ImageStub.Reply] = [
            "https://media.example.com/page-\(tag).png": image(png, type: "text/html"),
            "https://media.example.com/svg-\(tag).svg": image(Data("<svg onload='x()'/>".utf8), type: "image/svg+xml"),
            "https://media.example.com/json-\(tag).png": image(png, type: "application/json"),
            // No Content-Type (Foundation would sniff a PNG's magic bytes, so these are text).
            "https://media.example.com/none-\(tag).png": .init(chunks: [Data("plain words".utf8)]),
            "https://media.example.com/gone-\(tag).png": image(png, status: 404),
            "https://media.example.com/denied-\(tag).png": image(png, status: 403),
            "https://media.example.com/empty-\(tag).png": image(Data()),
        ]
        await withStub(table) {
            for url in table.keys {
                #expect(await LinkImageLoader.data(for: url) == nil, "\(url)")
            }
            #expect(ImageStub.requested.count == table.count, "each one was asked for, and none was kept")
        }
    }

    @Test func aRefusedPictureIsNotKeptInMemory() async {
        let url = "https://media.example.com/retry-\(UUID().uuidString).png"
        await withStub([url: image(png, type: "text/html")]) {
            #expect(await LinkImageLoader.data(for: url) == nil)
        }
        await withStub([url: image(png)]) {
            #expect(await LinkImageLoader.data(for: url) == png)
        }
    }

    @Test func aFailedRequestGivesNothing() async {
        await withStub([:]) {
            #expect(await LinkImageLoader.data(for: "https://media.example.com/unknown-\(UUID().uuidString).png") == nil)
        }
    }
}

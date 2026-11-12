//
//  ServicesLinkPreviewService.swift
//  Clearlist
//
//  Link previews (holiday plan M1): a linked page's title, picture and price,
//  from the link-preview Edge function, kept in memory and in local cache
//  files (never SwiftData, never synced or backed up), plus the guarded
//  loader for a preview's picture (docs/plans/designs/M1-links.md §1.1, §4.1).
//

import CryptoKit
import Foundation
import ImageIO
import Observation
#if canImport(UIKit)
import UIKit
#endif

// MARK: - Preview

/// What link-preview found on a page. Its JSON is the wire reply and the
/// cache file's `preview`, identical on Android.
nonisolated struct LinkPreview: Codable, Equatable, Sendable {
    nonisolated struct Price: Codable, Equatable, Sendable {
        /// The amount in the currency's minor unit (`MinorUnits`).
        var amountMinor: Int64
        /// ISO 4217 code.
        var currency: String
    }

    /// The site's favicon, fetched by the server (so rows never contact the site).
    nonisolated struct Icon: Codable, Equatable, Sendable {
        var mimeType: String
        var base64: String
    }

    var title: String
    var imageURL: String?
    var price: Price?
    var icon: Icon?

    init(title: String, imageURL: String? = nil, price: Price? = nil, icon: Icon? = nil) {
        self.title = title
        self.imageURL = imageURL
        self.price = price
        self.icon = icon
    }

    /// `ServerBounds.maxAmount` in pence.
    static let maxAmountMinor: Int64 = 9_999_999_999
    /// The magic-byte-sniffed types the server sends (§3.3); never SVG.
    static let iconTypes: Set<String> = ["image/png", "image/x-icon", "image/gif", "image/jpeg", "image/webp"]
    static let maxIconBytes = 32 * 1024

    /// The preview with each field that breaks the rules dropped, or nil when
    /// it has no title: the title non-empty once trimmed, the picture a valid
    /// link, the price 1…`maxAmountMinor` in a three-letter code, the icon a
    /// known type of at most 32 KiB.
    func validated() -> LinkPreview? {
        let title = LinkURL.trimmed(self.title)
        guard !title.isEmpty else { return nil }
        var result = LinkPreview(title: title)
        result.imageURL = imageURL.flatMap { LinkURL.normalized($0, allowSchemeless: false) }
        if let price, (1...Self.maxAmountMinor).contains(price.amountMinor), Self.isCurrencyCode(price.currency) {
            result.price = price
        }
        if let icon, Self.iconTypes.contains(icon.mimeType),
           let bytes = Data(base64Encoded: icon.base64), !bytes.isEmpty, bytes.count <= Self.maxIconBytes {
            result.icon = icon
        }
        return result
    }

    /// `^[A-Z]{3}$`.
    private static func isCurrencyCode(_ code: String) -> Bool {
        code.unicodeScalars.count == 3 && code.unicodeScalars.allSatisfy { ("A"..."Z").contains($0) }
    }

    /// A reply's fields read leniently, one by one, so a bad field is dropped
    /// rather than losing the whole preview. Nil without a string title.
    fileprivate init?(reply object: [String: Any]) {
        guard let title = object["title"] as? String else { return nil }
        self.init(title: title, imageURL: object["imageURL"] as? String)
        if let price = object["price"] as? [String: Any],
           let amount = Self.integer(price["amountMinor"]), let currency = price["currency"] as? String {
            self.price = Price(amountMinor: amount, currency: currency)
        }
        if let icon = object["icon"] as? [String: Any],
           let mimeType = icon["mimeType"] as? String, let base64 = icon["base64"] as? String {
            self.icon = Icon(mimeType: mimeType, base64: base64)
        }
    }

    /// A JSON number with no fraction that fits Int64 (not a boolean).
    fileprivate static func integer(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        let double = number.doubleValue
        guard double.isFinite, double.rounded() == double else { return nil }
        return Int64(exactly: double)
    }
}

/// How one request for a preview ended.
nonisolated enum LinkPreviewOutcome: Equatable, Sendable {
    case preview(LinkPreview)
    /// Rate limited: try again after this many seconds.
    case retryAfter(TimeInterval)
    /// The page has no preview, or the server refused it.
    case unavailable
    /// The request never got an answer.
    case offline
}

// MARK: - Cache files

/// `Library/Caches/link-previews/<sha256-hex of the link>.json`, one file per
/// link, at most 300 (the oldest by `fetchedAt` go first). The OS may purge
/// it; it's never backed up, never synced and not cleared on sign-out (device
/// data derived from public pages). Same format on Android:
/// `{"v":1,"link":"https://…","fetchedAt":<epoch s>,"preview":{…}}`.
nonisolated enum LinkPreviewCache {
    struct Entry: Codable, Equatable, Sendable {
        var v: Int
        var link: String
        /// Whole seconds since 1970.
        var fetchedAt: Int64
        var preview: LinkPreview

        init(link: String, fetchedAt: Date, preview: LinkPreview) {
            v = LinkPreviewCache.version
            self.link = link
            self.fetchedAt = Int64(ServerBounds.epochSeconds(fetchedAt) ?? 0)
            self.preview = preview
        }

        var fetchedDate: Date { Date(timeIntervalSince1970: TimeInterval(fetchedAt)) }
    }

    static let version = 1
    static let maxEntries = 300
    /// An entry is fresh for 7 days; a stale one still shows, and is refreshed.
    static let freshFor: TimeInterval = 7 * 24 * 60 * 60

    /// The app's cache folder for previews.
    static var directory: URL? {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent("link-previews", isDirectory: true)
    }

    /// The file name's stem: the link's SHA-256, lowercase hex.
    static func key(_ link: String) -> String {
        SHA256.hash(data: Data(link.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func fileURL(_ link: String, in directory: URL) -> URL {
        directory.appendingPathComponent(key(link) + ".json", isDirectory: false)
    }

    /// The stored entry for `link`, nil when there's none or it's unreadable.
    static func read(_ link: String, in directory: URL) -> Entry? {
        guard let data = try? Data(contentsOf: fileURL(link, in: directory)),
              var entry = try? JSONDecoder().decode(Entry.self, from: data),
              entry.v == version, entry.link == link,
              let preview = entry.preview.validated() else { return nil }
        entry.preview = preview
        return entry
    }

    /// Writes `entry` atomically, then deletes the oldest files beyond `limit`.
    static func write(_ entry: Entry, in directory: URL, limit: Int = maxEntries) {
        let manager = FileManager.default
        try? manager.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(entry) else { return }
        try? data.write(to: fileURL(entry.link, in: directory), options: .atomic)
        prune(in: directory, limit: limit)
    }

    /// Keeps the `limit` newest entries by `fetchedAt`; unreadable files go first.
    static func prune(in directory: URL, limit: Int = maxEntries) {
        let manager = FileManager.default
        guard let files = try? manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .filter({ $0.pathExtension == "json" }), files.count > limit else { return }
        struct Stamp: Decodable { let fetchedAt: Int64 }
        let stamped = files.map { file -> (Int64, String, URL) in
            let stamp = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(Stamp.self, from: $0) }
            return (stamp?.fetchedAt ?? .min, file.lastPathComponent, file)
        }
        let oldestFirst = stamped.sorted { ($0.0, $0.1) < ($1.0, $1.1) }
        for (_, _, file) in oldestFirst.prefix(files.count - limit) {
            try? manager.removeItem(at: file)
        }
    }
}

// MARK: - Previews

/// Every preview this device knows, loaded on demand: from memory, then the
/// cache files, then the network. Rows only `prime` (disk); Item Details and
/// the add bar `load`.
@MainActor @Observable
final class LinkPreviews {
    static let shared = LinkPreviews(
        fetch: { link in
            do {
                let reply = try await SupabaseManager.shared.linkPreview(url: link, language: Locale.current.identifier(.bcp47))
                return LinkPreviews.outcome(status: reply.status, data: reply.data)
            } catch {
                return .offline
            }
        },
        isSignedIn: { SupabaseManager.shared.isAuthenticated },
        directory: LinkPreviewCache.directory
    )

    /// Link → its preview, as views read it.
    private(set) var previews: [String: LinkPreview] = [:]

    /// How long a link isn't asked for again after an answer without a preview.
    static let unavailableBackoff: TimeInterval = 60 * 60
    static let offlineBackoff: TimeInterval = 5 * 60
    /// A rate limit holds every link for at least this long.
    static let minimumRetryAfter: TimeInterval = 60

    private let fetch: (String) async -> LinkPreviewOutcome
    private let isSignedIn: () -> Bool
    private let directory: URL?
    private let now: () -> Date
    @ObservationIgnored private var fetchedAt: [String: Date] = [:]
    /// Links whose cache file has been looked for (only this class writes them).
    @ObservationIgnored private var diskChecked: Set<String> = []
    @ObservationIgnored private var inFlight: [String: Task<LinkPreview?, Never>] = [:]
    @ObservationIgnored private var backoffUntil: [String: Date] = [:]
    /// The account's rate limit covers every link.
    @ObservationIgnored private var rateLimitedUntil: Date?
    #if canImport(UIKit)
    private let icons = NSCache<NSString, UIImage>()
    #endif

    init(fetch: @escaping (String) async -> LinkPreviewOutcome,
         isSignedIn: @escaping () -> Bool,
         directory: URL?,
         now: @escaping () -> Date = { Date() }) {
        self.fetch = fetch
        self.isSignedIn = isSignedIn
        self.directory = directory
        self.now = now
    }

    /// Reads the cache files of links not yet in memory. Never the network.
    func prime(_ links: Set<String>) async {
        await readFromDisk(links)
    }

    /// The link's preview. A fresh one in memory or on disk is answered with
    /// no network. Loads of one link share one request. Signed out, or within
    /// a backoff, the answer is nil (or a stale entry) with no network. A stale
    /// entry is answered at once and refreshed in the background.
    func load(_ link: String) -> Task<LinkPreview?, Never> {
        // Answers already known don't wait for the main actor.
        if let preview = previews[link], isFresh(link) { return Task.detached { preview } }
        let task = inFlight[link] ?? start(link)
        if let stale = previews[link] { return Task.detached { stale } }
        return task
    }

    /// The preview if it arrives within `limit`, else nil. A quick failure
    /// answers nil at once. The load keeps running after the limit, so a late
    /// preview is still stored (and `load` hands it over).
    func within(_ link: String, limit: Duration) async -> LinkPreview? {
        let load = load(link)
        // A known preview (a stale one is refreshing) needs no wait.
        if let known = previews[link] { return known }
        // Not a task group: it would wait for its child awaiting `load.value`
        // (which cancelling doesn't end). Neither racer needs the main actor.
        return await withCheckedContinuation { continuation in
            let answer = FirstAnswer(continuation)
            let timer = Task.detached {
                try? await Task.sleep(for: limit)
                // Cancelling makes the sleep throw at once: a cancelled timer must not answer nil, or it can beat
                // the preview that cancelled it.
                guard !Task.isCancelled else { return }
                answer.resume(nil)
            }
            Task.detached {
                let preview = await load.value
                answer.resume(preview)
                timer.cancel()
            }
        }
    }

    #if canImport(UIKit)
    /// The preview's favicon, decoded once.
    func iconImage(for link: String) -> UIImage? {
        // Read the preview first, so a view showing this observes its arrival.
        guard let icon = previews[link]?.icon else { return nil }
        if let cached = icons.object(forKey: link as NSString) { return cached }
        guard let data = Data(base64Encoded: icon.base64),
              let thumbnail = ImageDownsampler.thumbnail(data, maxPixelSize: ImageDownsampler.iconPixels) else { return nil }
        let image = UIImage(cgImage: thumbnail)
        icons.setObject(image, forKey: link as NSString)
        return image
    }
    #endif

    /// The Edge function's reply read: a 200 is validated (`LinkPreview.validated`),
    /// a 429 with `retryAfter` asks to wait, anything else is unavailable.
    nonisolated static func outcome(status: Int, data: Data) -> LinkPreviewOutcome {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        if status == 429 {
            guard let number = object?["retryAfter"] as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  number.doubleValue.isFinite, number.doubleValue >= 0 else { return .unavailable }
            return .retryAfter(number.doubleValue)
        }
        guard status == 200, let object, let preview = LinkPreview(reply: object)?.validated() else { return .unavailable }
        return .preview(preview)
    }

    // MARK: Loading

    private func start(_ link: String) -> Task<LinkPreview?, Never> {
        let task = Task { await self.resolve(link) }
        inFlight[link] = task
        return task
    }

    private func resolve(_ link: String) async -> LinkPreview? {
        defer { inFlight[link] = nil }
        if previews[link] == nil { await readFromDisk([link]) }
        if let preview = previews[link], isFresh(link) { return preview }
        guard isSignedIn(), !isBackingOff(link) else { return previews[link] }
        switch await fetch(link) {
        case .preview(let preview):
            let fetched = now()
            store(preview, for: link, fetchedAt: fetched)
            await persist(LinkPreviewCache.Entry(link: link, fetchedAt: fetched, preview: preview))
            return preview
        case .retryAfter(let seconds):
            rateLimitedUntil = now().addingTimeInterval(max(seconds, Self.minimumRetryAfter))
        case .unavailable:
            backoffUntil[link] = now().addingTimeInterval(Self.unavailableBackoff)
        case .offline:
            backoffUntil[link] = now().addingTimeInterval(Self.offlineBackoff)
        }
        return previews[link]
    }

    private func isFresh(_ link: String) -> Bool {
        guard let fetched = fetchedAt[link] else { return false }
        return now().timeIntervalSince(fetched) < LinkPreviewCache.freshFor
    }

    private func isBackingOff(_ link: String) -> Bool {
        let now = now()
        if let until = rateLimitedUntil, now < until { return true }
        if let until = backoffUntil[link], now < until { return true }
        return false
    }

    fileprivate func store(_ preview: LinkPreview, for link: String, fetchedAt date: Date) {
        if previews[link] != preview { previews[link] = preview }
        fetchedAt[link] = date
        diskChecked.insert(link)
        backoffUntil[link] = nil
        #if canImport(UIKit)
        icons.removeObject(forKey: link as NSString)
        #endif
    }

    private func readFromDisk(_ links: Set<String>) async {
        guard let directory else { return }
        let wanted = links.filter { previews[$0] == nil && !diskChecked.contains($0) }
        guard !wanted.isEmpty else { return }
        diskChecked.formUnion(wanted)
        let entries = await Task.detached(priority: .utility) {
            wanted.compactMap { LinkPreviewCache.read($0, in: directory) }
        }.value
        for entry in entries where previews[entry.link] == nil {
            store(entry.preview, for: entry.link, fetchedAt: entry.fetchedDate)
        }
    }

    private func persist(_ entry: LinkPreviewCache.Entry) async {
        guard let directory else { return }
        await Task.detached(priority: .utility) {
            LinkPreviewCache.write(entry, in: directory)
        }.value
    }
}

/// Resumes a continuation with whichever answer comes first.
nonisolated private final class FirstAnswer: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<LinkPreview?, Never>?

    init(_ continuation: CheckedContinuation<LinkPreview?, Never>) {
        self.continuation = continuation
    }

    func resume(_ value: LinkPreview?) {
        lock.lock()
        let pending = continuation
        continuation = nil
        lock.unlock()
        pending?.resume(returning: value)
    }
}

// MARK: - Preview pictures

/// Decodes an image no larger than a bound, never at full size: a 2 MiB PNG
/// can claim billions of pixels, and a 32 KiB icon tens of megapixels.
nonisolated enum ImageDownsampler {
    /// The card's picture: 3x of a phone's content width.
    static let cardPixels = 1320
    /// The icon beside the host (20 pt) at 3x.
    static let iconPixels = 60

    /// The image scaled so neither side exceeds `maxPixelSize` (never enlarged),
    /// decoded now rather than when first drawn. Nil when `data` isn't an image.
    static func thumbnail(_ data: Data, maxPixelSize: Int) -> CGImage? {
        let sourceOptions = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithData(data as CFData, sourceOptions) else { return nil }
        let options = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
        ] as CFDictionary
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options)
    }
}

/// Loads a preview's picture on the device (the user opened Item Details):
/// https on a public host only, every redirect re-checked, image types other
/// than SVG, at most 2 MiB, the last 8 kept in memory. Never `AsyncImage`,
/// which has no size cap.
///
/// Hosts that are IP literals or local names are refused before any request
/// (`LinkURL.normalized`, here and on every redirect). Known gap: URLSession
/// gives no hook to check the address a public name resolves to, so a name
/// whose DNS points at a private address is not caught on iOS (Android pins
/// this with PublicDns and PublicSocketFactory). The reply is only ever
/// decoded as an image and never shown as text, which limits the exposure.
nonisolated enum LinkImageLoader {
    static let maxBytes = 2 * 1024 * 1024
    static let timeout: TimeInterval = 15

    nonisolated(unsafe) fileprivate static let cache: NSCache<NSString, NSData> = {
        let cache = NSCache<NSString, NSData>()
        cache.countLimit = 8
        return cache
    }()

    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.timeoutIntervalForRequest = timeout
        // The idle timeout alone lets a host trickle a byte at a time for days.
        configuration.timeoutIntervalForResource = timeout
        return URLSession(configuration: configuration, delegate: PublicRedirectGuard(), delegateQueue: nil)
    }()

    /// The picture, downsampled to the card's size off the main actor, or nil
    /// when the URL, the reply, its size or its content is refused.
    @concurrent static func image(for urlString: String) async -> CGImage? {
        guard let data = await data(for: urlString) else { return nil }
        return ImageDownsampler.thumbnail(data, maxPixelSize: ImageDownsampler.cardPixels)
    }

    /// The picture's bytes, or nil when the URL, the reply or its size is refused.
    @concurrent static func data(for urlString: String) async -> Data? {
        guard let link = LinkURL.normalized(urlString, allowSchemeless: false), let url = URL(string: link) else { return nil }
        if let cached = cache.object(forKey: link as NSString) { return cached as Data }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.setValue("image/*", forHTTPHeaderField: "Accept")
        do {
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200,
                  isAllowedImage(mimeType: http.mimeType),
                  http.expectedContentLength <= Int64(maxBytes) else { return nil }
            var data = Data()
            if http.expectedContentLength > 0 { data.reserveCapacity(Int(http.expectedContentLength)) }
            for try await byte in bytes {
                data.append(byte)
                guard data.count <= maxBytes else { return nil }
            }
            guard !data.isEmpty else { return nil }
            cache.setObject(data as NSData, forKey: link as NSString)
            return data
        } catch {
            return nil
        }
    }

    /// `image/*`, except SVG (scriptable, and not a bitmap).
    static func isAllowedImage(mimeType: String?) -> Bool {
        guard let type = mimeType?.lowercased(), type.hasPrefix("image/") else { return false }
        return !type.hasPrefix("image/svg")
    }
}

/// Cancels any redirect that isn't to a valid public https link
/// (`LinkURL.normalized`): a copy of the recipe importer's guard
/// (`ServicesRecipeImportService.swift` `RecipeRedirectGuard`) with the link rules.
nonisolated final class PublicRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static func allows(_ url: URL?) -> Bool {
        guard let redirect = url?.absoluteString else { return false }
        return LinkURL.normalized(redirect, allowSchemeless: false) != nil
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(Self.allows(request.url) ? request : nil)
    }
}

#if DEBUG && canImport(UIKit)
/// `-clearlist.uiTestSeedLinkPreview YES` gives `https://www.example.com/kettle` a preview
/// ("Kettle 1.7L", GBP 24.99) with a picture already in the loader's memory, so UI tests
/// can see the card without a server.
enum UITestLinkPreviewSeed {
    static let launchKey = "clearlist.uiTestSeedLinkPreview"
    static let link = "https://www.example.com/kettle"
    static let imageURL = "https://media.example.com/kettle.png"

    @MainActor static func seedIfRequested(defaults: UserDefaults = .standard) {
        guard defaults.bool(forKey: launchKey), let picture = png() else { return }
        LinkImageLoader.seed(picture, for: imageURL)
        LinkPreviews.shared.seedForUITest(
            LinkPreview(title: "Kettle 1.7L", imageURL: imageURL, price: .init(amountMinor: 2499, currency: "GBP")),
            for: link
        )
    }

    private static func png() -> Data? {
        let width = 600, height = 400
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.setFillColor(red: 0.9, green: 0.5, blue: 0.1, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        guard let image = context.makeImage() else { return nil }
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, "public.png" as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, nil)
        return CGImageDestinationFinalize(destination) ? data as Data : nil
    }
}

extension LinkPreviews {
    func seedForUITest(_ preview: LinkPreview, for link: String) {
        store(preview, for: link, fetchedAt: Date())
    }
}

extension LinkImageLoader {
    static func seed(_ data: Data, for urlString: String) {
        guard let link = LinkURL.normalized(urlString, allowSchemeless: false) else { return }
        cache.setObject(data as NSData, forKey: link as NSString)
    }
}
#endif

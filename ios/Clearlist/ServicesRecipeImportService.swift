//
//  ServicesRecipeImportService.swift
//  Clearlist
//
//  Fetches recipe URLs and parses Schema.org Recipe JSON-LD
//  structured data. No third-party dependencies.
//

import Foundation

// MARK: - Parsed Recipe Result

nonisolated struct ParsedRecipe {
    let name: String
    let imageURL: String?
    let servings: String?
    let prepTime: String?
    let cookTime: String?
    let ingredients: [String]
    let instructions: [String]
    let sourceURL: String
}

// MARK: - Import Error

nonisolated enum RecipeImportError: LocalizedError {
    case invalidURL
    case fetchFailed(Error)
    case noRecipeFound
    case parsingFailed

    var errorDescription: String? {
        switch self {
        case .invalidURL:         return "That link isn't valid."
        // The request's own text goes to the log, never to the sheet (house style; audit M10).
        case .fetchFailed(let e): return "Couldn't load the page. \(ErrorText.message(for: e))"
        case .noRecipeFound:      return "No recipe found on this page."
        case .parsingFailed:      return "Couldn't read the recipe on this page."
        }
    }
}

// MARK: - SSRF Redirect Guard

/// Cancels any redirect that is not https to a public host whose resolved
/// addresses are all public, so a recipe URL can't bounce the device into an
/// SSRF request. Relative `Location` headers are resolved against the current URL.
nonisolated final class RecipeRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let resolver: any RecipeHostResolving
    let maxRedirects: Int
    private let lock = NSLock()
    private var redirectsFollowed = 0
    private var exceededRedirectLimit = false
    private var rejectedRedirect = false

    var redirectOutcome: (exceeded: Bool, rejected: Bool) {
        lock.lock(); defer { lock.unlock() }
        return (exceededRedirectLimit, rejectedRedirect)
    }

    init(resolver: any RecipeHostResolving = SystemRecipeHostResolver(), maxRedirects: Int = RecipeImportService.maxRedirects) {
        self.resolver = resolver
        self.maxRedirects = maxRedirects
    }

    /// The URL a redirect should follow, or `nil` when it must be cancelled.
    nonisolated func allowedRedirect(from response: HTTPURLResponse, newRequest request: URLRequest) -> URLRequest? {
        lock.lock()
        defer { lock.unlock() }
        if redirectsFollowed >= maxRedirects {
            exceededRedirectLimit = true
            return nil
        }
        guard let target = Self.redirectTarget(response: response, request: request),
              RecipeImportService.isAllowedFetchURL(target, resolver: resolver) else {
            rejectedRedirect = true
            return nil
        }
        redirectsFollowed += 1
        var next = request
        next.url = target
        return next
    }

    /// Resolves a relative `Location` against the response URL (or the request URL).
    nonisolated static func redirectTarget(response: HTTPURLResponse, request: URLRequest) -> URL? {
        if let location = response.value(forHTTPHeaderField: "Location")?.trimmingCharacters(in: .whitespacesAndNewlines),
           !location.isEmpty {
            let base = response.url ?? request.url
            return URL(string: location, relativeTo: base)?.absoluteURL
        }
        return request.url
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask,
                                willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest,
                                completionHandler: @escaping (URLRequest?) -> Void) {
        let next = allowedRedirect(from: response, newRequest: request)
        if next == nil { task.cancel() }
        completionHandler(next)
    }
}

// MARK: - Streaming page fetch

/// Caps a recipe page while it streams in. Bytes that would take the buffer
/// over `maxBytes` are not appended; the caller cancels the task.
nonisolated struct RecipeBodyBuffer {
    let maxBytes: Int
    private(set) var data = Data()
    private(set) var peakCount = 0

    /// Appends `chunk` when it fits. Returns `false` without appending when it would exceed the cap.
    mutating func append(_ chunk: Data) -> Bool {
        if data.count + chunk.count > maxBytes { return false }
        data.append(chunk)
        peakCount = max(peakCount, data.count)
        return true
    }
}

/// Streams a recipe page with a byte cap, cancelling before the buffer exceeds it.
nonisolated final class RecipePageFetcher: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let userAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    private let resolver: any RecipeHostResolving
    private let configuration: URLSessionConfiguration
    private let maxBytes: Int
    private let maxRedirects: Int

    private let lock = NSLock()
    private var buffer: RecipeBodyBuffer
    private var continuation: CheckedContinuation<Data, Error>?
    private var session: URLSession?
    private var task: URLSessionDataTask?
    private var redirectGuard: RecipeRedirectGuard?
    private var finished = false
    private var tooLarge = false
    private var cancelled = false
    /// Peak bytes held while streaming; tests read this to confirm the cap.
    private(set) var peakBufferedBytes = 0

    init(resolver: any RecipeHostResolving = SystemRecipeHostResolver(),
         configuration: URLSessionConfiguration = RecipeImportService.recipeSessionConfiguration(),
         maxBytes: Int = RecipeImportService.maxResponseBytes,
         maxRedirects: Int = RecipeImportService.maxRedirects) {
        self.resolver = resolver
        RecipeImportService.harden(configuration)
        self.configuration = configuration
        self.maxBytes = maxBytes
        self.maxRedirects = maxRedirects
        self.buffer = RecipeBodyBuffer(maxBytes: maxBytes)
    }

    func fetch(_ url: URL) async throws -> Data {
        guard await RecipeImportService.isAllowedFetchURL(url, resolver: resolver) else {
            throw RecipeImportError.invalidURL
        }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
                self.lock.lock()
                self.continuation = continuation
                let alreadyCancelled = self.cancelled
                self.lock.unlock()
                if alreadyCancelled {
                    self.finish(.failure(CancellationError()))
                    return
                }

                var request = URLRequest(url: url, timeoutInterval: 20)
                request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")

                let redirectGuard = RecipeRedirectGuard(resolver: self.resolver, maxRedirects: self.maxRedirects)
                let session = URLSession(configuration: self.configuration, delegate: self, delegateQueue: nil)
                let task = session.dataTask(with: request)
                self.lock.lock()
                self.redirectGuard = redirectGuard
                self.session = session
                self.task = task
                let cancelledBeforeResume = self.cancelled
                self.lock.unlock()
                if cancelledBeforeResume {
                    task.cancel()
                    session.invalidateAndCancel()
                    self.lock.lock()
                    self.session = nil
                    self.task = nil
                    self.lock.unlock()
                    self.finish(.failure(CancellationError()))
                    return
                }
                task.resume()
            }
        } onCancel: {
            self.lock.lock()
            self.cancelled = true
            let task = self.task
            self.lock.unlock()
            task?.cancel()
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask,
                                willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest,
                                completionHandler: @escaping (URLRequest?) -> Void) {
        let next = redirectGuard?.allowedRedirect(from: response, newRequest: request)
        if next == nil { task.cancel() }
        completionHandler(next)
    }

    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                                didReceive response: URLResponse,
                                completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        if response.expectedContentLength > Int64(maxBytes) {
            lock.lock()
            tooLarge = true
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        if let http = response as? HTTPURLResponse,
           let raw = http.value(forHTTPHeaderField: "Content-Length")?.trimmingCharacters(in: .whitespacesAndNewlines),
           let length = Int64(raw), length > Int64(maxBytes) {
            lock.lock()
            tooLarge = true
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        completionHandler(.allow)
    }

    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.lock()
        let accepted = buffer.append(data)
        peakBufferedBytes = buffer.peakCount
        if !accepted { tooLarge = true }
        lock.unlock()
        if !accepted { dataTask.cancel() }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let tooLarge = self.tooLarge
        let outcome = redirectGuard?.redirectOutcome ?? (false, false)
        let exceeded = outcome.exceeded
        let rejected = outcome.rejected
        let cancelled = self.cancelled
        let body = buffer.data
        peakBufferedBytes = buffer.peakCount
        self.session = nil
        self.task = nil
        lock.unlock()

        session.finishTasksAndInvalidate()

        if tooLarge {
            finish(.failure(RecipeImportError.parsingFailed))
            return
        }
        if exceeded {
            finish(.failure(RecipeImportError.fetchFailed(URLError(.httpTooManyRedirects))))
            return
        }
        if rejected {
            finish(.failure(RecipeImportError.invalidURL))
            return
        }
        if cancelled {
            finish(.failure(CancellationError()))
            return
        }
        if let error {
            finish(.failure(RecipeImportError.fetchFailed(error)))
            return
        }
        finish(.success(body))
    }

    private func finish(_ result: Result<Data, Error>) {
        lock.lock()
        guard !finished, let continuation else {
            lock.unlock()
            return
        }
        finished = true
        self.continuation = nil
        lock.unlock()
        continuation.resume(with: result)
    }
}

// MARK: - Recipe Import Service

struct RecipeImportService {

    /// Largest page we'll buffer/parse — bounds memory and parse time on a
    /// hostile or runaway page.
    nonisolated static let maxResponseBytes = 5 * 1024 * 1024

    /// Matches Android `RecipePageFetcher.maxRedirects`.
    nonisolated static let maxRedirects = 16

    /// Rejects loopback, link-local (incl. the cloud metadata address), and
    /// private IPv4/IPv6 hosts; only public hosts are fetchable. Literal
    /// addresses are judged with `PublicAddress`, including IPv4-mapped IPv6.
    nonisolated static func isPublicHost(_ host: String) -> Bool {
        var h = host.lowercased()
        if h.hasPrefix("[") && h.hasSuffix("]") { h = String(h.dropFirst().dropLast()) }
        while h.hasSuffix(".") { h.removeLast() }
        guard !h.isEmpty, h != "localhost",
              !h.hasSuffix(".localhost"),
              !h.hasSuffix(".local"), !h.hasSuffix(".internal") else { return false }

        if let readings = PublicAddress.literal(h) {
            return !readings.isEmpty && readings.allSatisfy(PublicAddress.isPublic)
        }

        // Single-label names (`intranet`, `printer`) are treated as internal.
        if !h.contains(".") { return false }
        return true
    }

    /// Ephemeral session with no cache, no cookies, and a 30 s resource timeout.
    nonisolated static func recipeSessionConfiguration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        harden(configuration)
        return configuration
    }

    nonisolated static func harden(_ configuration: URLSessionConfiguration) {
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.timeoutIntervalForResource = 30
    }

    /// Whether `url` may be fetched: https, a public host, and every resolved
    /// address public. Fails closed when DNS fails, returns nothing, or any
    /// address is non-public.
    ///
    /// URLSession still performs its own lookup when it connects. iOS has no
    /// public API to pin that connection to the addresses checked here while
    /// keeping TLS hostname verification, so a rebinding resolver could still
    /// change the answer between this check and the connect. The check is
    /// repeated on every redirect.
    ///
    /// Redirect-time check: `URLSession` calls this on its background delegate queue,
    /// so the synchronous resolver is safe here.
    nonisolated static func isAllowedFetchURL(_ url: URL, resolver: any RecipeHostResolving) -> Bool {
        guard let host = fetchHost(url) else { return false }
        if PublicAddress.literal(host) != nil { return true }
        let resolved: [[UInt8]]
        do {
            resolved = try resolver.resolve(host)
        } catch {
            return false
        }
        guard !resolved.isEmpty else { return false }
        return resolved.allSatisfy(PublicAddress.isPublic)
    }

    /// Initial-request check: DNS runs off `MainActor` so `getaddrinfo` cannot
    /// block the main thread.
    nonisolated static func isAllowedFetchURL(_ url: URL, resolver: any RecipeHostResolving) async -> Bool {
        guard let host = fetchHost(url) else { return false }
        if PublicAddress.literal(host) != nil { return true }
        let resolved: [[UInt8]]
        do {
            resolved = try await resolver.resolveOffMainActor(host)
        } catch {
            return false
        }
        guard !resolved.isEmpty else { return false }
        return resolved.allSatisfy(PublicAddress.isPublic)
    }

    nonisolated private static func fetchHost(_ url: URL) -> String? {
        guard url.scheme?.lowercased() == "https",
              let raw = url.host, isPublicHost(raw) else { return nil }
        var host = raw.lowercased()
        while host.hasSuffix(".") { host.removeLast() }
        return host
    }

    /// Preview images: `http`/`https` to a public host. `nil` when `AsyncImage`
    /// must not load the URL.
    nonisolated static func previewImageURL(from raw: String?) -> URL? {
        guard let raw, let url = URL(string: raw) else { return nil }
        let scheme = url.scheme?.lowercased()
        guard scheme == "http" || scheme == "https",
              let host = url.host, isPublicHost(host) else { return nil }
        return url
    }

    /// Cached compiled regex for JSON-LD extraction — compiled once, reused across imports.
    nonisolated(unsafe) private static let jsonLDRegex: NSRegularExpression? = {
        let pattern = #"<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>([\s\S]*?)</script>"#
        return try? NSRegularExpression(pattern: pattern, options: .caseInsensitive)
    }()

    /// Fetch a URL and extract Schema.org Recipe JSON-LD data.
    nonisolated static func importRecipe(from urlString: String) async throws -> ParsedRecipe {
        try await importRecipe(from: urlString, resolver: SystemRecipeHostResolver(),
                               configuration: recipeSessionConfiguration())
    }

    /// Testable entry: injectable DNS and session (a stub `URLProtocol` in tests).
    nonisolated static func importRecipe(from urlString: String,
                             resolver: any RecipeHostResolving,
                             configuration: URLSessionConfiguration,
                             maxResponseBytes: Int = RecipeImportService.maxResponseBytes,
                             maxRedirects: Int = RecipeImportService.maxRedirects) async throws -> ParsedRecipe {
        // SSRF guard: only fetch https public hosts. A user-supplied URL (or a
        // redirect from one) must not be able to reach http://, localhost, the
        // link-local metadata address, or an internal/private network.
        guard let url = URL(string: urlString) else {
            throw RecipeImportError.invalidURL
        }

        let data: Data
        do {
            let fetcher = RecipePageFetcher(resolver: resolver, configuration: configuration,
                                            maxBytes: maxResponseBytes, maxRedirects: maxRedirects)
            data = try await fetcher.fetch(url)
        } catch let error as RecipeImportError {
            throw error
        } catch {
            throw RecipeImportError.fetchFailed(error)
        }

        // Fall back to Latin-1 for the still-common recipe sites served as
        // ISO-8859-1/Windows-1252; it never fails to decode and preserves the
        // ASCII <script> tags and JSON-LD we actually parse.
        guard let html = String(data: data, encoding: .utf8)
                ?? String(data: data, encoding: .isoLatin1) else {
            throw RecipeImportError.parsingFailed
        }

        let jsonLDBlocks = extractJSONLD(from: html)

        for block in jsonLDBlocks {
            if let recipe = parseRecipeFromJSONLD(block, sourceURL: urlString) {
                return recipe
            }
        }

        throw RecipeImportError.noRecipeFound
    }

    // MARK: - JSON-LD Extraction

    nonisolated static func extractJSONLD(from html: String) -> [String] {
        guard let regex = jsonLDRegex else { return [] }

        var blocks: [String] = []
        let nsString = html as NSString
        let results = regex.matches(in: html, range: NSRange(location: 0, length: nsString.length))

        for match in results {
            if match.numberOfRanges >= 2 {
                let content = nsString.substring(with: match.range(at: 1))
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !content.isEmpty {
                    blocks.append(content)
                }
            }
        }

        return blocks
    }

    // MARK: - JSON-LD Parsing

    /// First Recipe in a JSON-LD block: a Recipe object, an array of objects, or either
    /// with the Recipe nested in `@graph`.
    nonisolated static func parseRecipeFromJSONLD(_ jsonString: String, sourceURL: String) -> ParsedRecipe? {
        guard let data = jsonString.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) else {
            return nil
        }

        let objects = (json as? [[String: Any]]) ?? (json as? [String: Any]).map { [$0] } ?? []
        for object in objects {
            let candidates = [object] + ((object["@graph"] as? [[String: Any]]) ?? [])
            for candidate in candidates {
                if let recipe = extractRecipe(from: candidate, sourceURL: sourceURL) {
                    return recipe
                }
            }
        }
        return nil
    }

    nonisolated private static func extractRecipe(from dict: [String: Any], sourceURL: String) -> ParsedRecipe? {
        guard let type = dict["@type"] else { return nil }

        let isRecipe: Bool
        if let typeString = type as? String {
            isRecipe = typeString == "Recipe"
        } else if let typeArray = type as? [String] {
            isRecipe = typeArray.contains("Recipe")
        } else {
            isRecipe = false
        }

        guard isRecipe else { return nil }
        guard let name = dict["name"] as? String else { return nil }

        let ingredients = (dict["recipeIngredient"] as? [String]) ?? []
        guard !ingredients.isEmpty else { return nil }

        let instructions = parseInstructions(dict["recipeInstructions"])

        let imageURL: String? = {
            if let str = dict["image"] as? String { return str }
            if let obj = dict["image"] as? [String: Any] { return obj["url"] as? String }
            if let arr = dict["image"] as? [Any] {
                if let first = arr.first as? String { return first }
                if let first = arr.first as? [String: Any] { return first["url"] as? String }
            }
            return nil
        }()

        let servings: String? = {
            if let str = dict["recipeYield"] as? String { return str }
            if let arr = dict["recipeYield"] as? [String] { return arr.first }
            if let num = dict["recipeYield"] as? Int { return "\(num)" }
            return nil
        }()

        return ParsedRecipe(
            name: name,
            imageURL: imageURL,
            servings: servings,
            prepTime: formatISODuration(dict["prepTime"] as? String),
            cookTime: formatISODuration(dict["cookTime"] as? String),
            ingredients: ingredients,
            instructions: instructions,
            sourceURL: sourceURL
        )
    }

    // MARK: - Helpers

    nonisolated private static func parseInstructions(_ value: Any?) -> [String] {
        if let arr = value as? [String] { return arr }
        if let str = value as? String { return [str] }
        if let steps = value as? [[String: Any]] {
            return steps.compactMap { step in
                if let text = step["text"] as? String { return text }
                if let name = step["name"] as? String { return name }
                return nil
            }
        }
        return []
    }

    /// Convert ISO 8601 duration (e.g., "PT30M", "PT1H15M") to human-readable string.
    nonisolated static func formatISODuration(_ iso: String?) -> String? {
        guard let iso = iso, iso.hasPrefix("PT") else { return iso }
        let str = String(iso.dropFirst(2))

        var hours = 0
        var minutes = 0

        if let hRange = str.range(of: #"(\d+)H"#, options: .regularExpression) {
            let numStr = str[hRange].dropLast()
            hours = Int(numStr) ?? 0
        }
        if let mRange = str.range(of: #"(\d+)M"#, options: .regularExpression) {
            let numStr = str[mRange].dropLast()
            minutes = Int(numStr) ?? 0
        }

        if hours > 0 && minutes > 0 { return "\(hours)h \(minutes)m" }
        if hours > 0 { return "\(hours)h" }
        if minutes > 0 { return "\(minutes)m" }
        return nil
    }
}

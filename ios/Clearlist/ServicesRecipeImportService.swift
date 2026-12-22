//
//  ServicesRecipeImportService.swift
//  Clearlist
//
//  Fetches recipe URLs and parses Schema.org Recipe JSON-LD
//  structured data. No third-party dependencies.
//

import Foundation

// MARK: - Parsed Recipe Result

struct ParsedRecipe {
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

enum RecipeImportError: LocalizedError {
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

/// Cancels any redirect to a non-https or private/internal host, so a recipe URL
/// can't be used to bounce the device into an SSRF request. It also reads the page as it
/// arrives and stops at `limit`: a reply that names no length, or never ends, is cut off.
/// One per request.
final class RecipeRedirectGuard: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let limit: Int
    // Touched only on the session's delegate queue, which is serial.
    nonisolated(unsafe) private var body = Data()
    nonisolated(unsafe) private var tooBig = false
    nonisolated(unsafe) private var done: CheckedContinuation<Data, Error>?

    init(limit: Int = RecipeImportService.maxResponseBytes) { self.limit = limit }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask,
                                willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest,
                                completionHandler: @escaping (URLRequest?) -> Void) {
        guard let url = request.url, url.scheme?.lowercased() == "https",
              let host = url.host, RecipeImportService.isPublicHost(host) else {
            completionHandler(nil)
            return
        }
        completionHandler(request)
    }

    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask,
                                didReceive response: URLResponse,
                                completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        tooBig = response.expectedContentLength > Int64(limit)
        completionHandler(tooBig ? .cancel : .allow)
    }

    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !tooBig else { return }
        body.append(data)
        if body.count > limit {
            tooBig = true
            body = Data()
            dataTask.cancel()
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if tooBig {
            done?.resume(throwing: RecipeImportError.parsingFailed)
        } else if let error {
            done?.resume(throwing: error)
        } else {
            done?.resume(returning: body)
        }
        done = nil
    }

    /// The body of `request`. The session must have this as its delegate.
    func read(_ request: URLRequest, in session: URLSession) async throws -> Data {
        let task = session.dataTask(with: request)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                done = continuation
                task.resume()
            }
        } onCancel: {
            task.cancel()
        }
    }
}

// MARK: - Recipe Import Service

struct RecipeImportService {

    /// Rejects loopback, link-local (incl. the cloud metadata address), and
    /// private IPv4/IPv6 hosts; only public hosts are fetchable.
    nonisolated static func isPublicHost(_ host: String) -> Bool {
        let h = host.lowercased()
        guard !h.isEmpty, h != "localhost",
              !h.hasSuffix(".local"), !h.hasSuffix(".internal") else { return false }

        if h.contains(":") { // IPv6 literal: block ::1, link-local fe80::/10, unique-local fc00::/7
            if h == "::1" || h.hasPrefix("fe8") || h.hasPrefix("fe9") || h.hasPrefix("fea")
                || h.hasPrefix("feb") || h.hasPrefix("fc") || h.hasPrefix("fd") { return false }
            return true
        }

        let parts = h.split(separator: ".")
        if parts.count == 4 {
            let octets = parts.compactMap { Int($0) }
            if octets.count == 4, octets.allSatisfy({ (0...255).contains($0) }) {
                switch (octets[0], octets[1]) {
                case (10, _), (127, _), (0, _), (169, 254), (192, 168): return false
                case (172, 16...31): return false
                default: break
                }
            }
        }
        return true
    }

    /// Cached compiled regex for JSON-LD extraction — compiled once, reused across imports.
    private static let jsonLDRegex: NSRegularExpression? = {
        let pattern = #"<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>([\s\S]*?)</script>"#
        return try? NSRegularExpression(pattern: pattern, options: .caseInsensitive)
    }()

    /// Largest page we'll buffer/parse — bounds memory and parse time on a
    /// hostile or runaway page.
    nonisolated static let maxResponseBytes = 5 * 1024 * 1024

    /// Fetch a URL and extract Schema.org Recipe JSON-LD data.
    static func importRecipe(from urlString: String) async throws -> ParsedRecipe {
        let html = try await fetchHTML(from: urlString)
        for block in extractJSONLD(from: html) {
            if let recipe = parseRecipeFromJSONLD(block, sourceURL: urlString) {
                return recipe
            }
        }
        throw RecipeImportError.noRecipeFound
    }

    /// The page at a link, fetched safely.
    static func fetchHTML(from urlString: String,
                          configuration: URLSessionConfiguration = .ephemeral) async throws -> String {
        // SSRF guard: only fetch https public hosts. A user-supplied URL (or a
        // redirect from one) must not be able to reach http://, localhost, the
        // link-local metadata address, or an internal/private network.
        guard let url = URL(string: urlString),
              url.scheme?.lowercased() == "https",
              let host = url.host, isPublicHost(host) else {
            throw RecipeImportError.invalidURL
        }

        var request = URLRequest(url: url, timeoutInterval: 20)
        request.setValue(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1",
            forHTTPHeaderField: "User-Agent"
        )

        // Ephemeral session (no page caching) with a delegate that re-validates
        // every redirect target against the same SSRF rules.
        let reader = RecipeRedirectGuard()
        let session = URLSession(configuration: configuration, delegate: reader, delegateQueue: nil)
        defer { session.invalidateAndCancel() }

        let data: Data
        do {
            data = try await reader.read(request, in: session)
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

        return html
    }

    // MARK: - JSON-LD Extraction

    static func extractJSONLD(from html: String) -> [String] {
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
    static func parseRecipeFromJSONLD(_ jsonString: String, sourceURL: String) -> ParsedRecipe? {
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

    private static func extractRecipe(from dict: [String: Any], sourceURL: String) -> ParsedRecipe? {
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

    private static func parseInstructions(_ value: Any?) -> [String] {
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

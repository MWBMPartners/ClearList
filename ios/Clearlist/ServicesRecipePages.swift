//
//  ServicesRecipePages.swift
//  Clearlist
//
//  A recipe read from pictures of its pages (android/docs/API_CONTRACT.md §21): up to six, read together as one recipe by the AI,
//  or on this device. Every picture is painted before it is sent (`PhotoRedaction`), and nothing is saved here. Words are
//  OWNER REVIEW.
//

import Foundation
import Observation
import PDFKit
import UIKit

/// What the AI read. `titlePrinted` false: the title is its suggestion. `unclear`: something was left out.
nonisolated struct RecipePagesReading: Equatable, Sendable {
    var title = ""
    var titlePrinted = true
    var servings: Int?
    var prepMinutes: Int?
    var cookMinutes: Int?
    var ingredients: [String] = []
    var steps: [String] = []
    var unclear = false
}

extension AskClient {
    /// The server gives the model 90 seconds.
    nonisolated static let recipeTimeout: TimeInterval = 120

    func recipeStatus() async throws -> AskStatus { try Self.status(try await call(["op": "recipe_status"])) }

    /// `version`: the wording's, or nil to withdraw.
    @discardableResult
    func recipeConsent(version: Int?) async throws -> AskStatus {
        try Self.status(try await call(["op": "recipe_consent", "version": version.map { $0 as Any } ?? NSNull()]))
    }

    /// One reading, never repeated here: `unit` is new each time.
    func recipe(pictures: [Data]) async throws -> RecipePagesReading {
        let json = try await call(["op": "recipe", "unit": UUID().uuidString.lowercased(), "pictures": pictures.map { $0.base64EncodedString() }],
                                  timeout: Self.recipeTimeout)
        guard let recipe = json["recipe"], let title = recipe["title"]?.string,
              let ingredients = recipe["ingredients"]?.array, let steps = recipe["steps"]?.array else { throw AskFailure.unreachable }
        return RecipePagesReading(title: title, titlePrinted: recipe["title_printed"] != .bool(false), servings: recipe["servings"]?.int,
                             prepMinutes: recipe["prep_minutes"]?.int, cookMinutes: recipe["cook_minutes"]?.int,
                             ingredients: ingredients.compactMap(\.string), steps: steps.compactMap(\.string),
                             unclear: recipe["unclear"] == .bool(true))
    }
}

extension RecipeForm {
    init(_ reading: RecipePagesReading) {
        self.init()
        title = reading.title
        servings = reading.servings.map(String.init) ?? ""
        prepMinutes = reading.prepMinutes.map(String.init) ?? ""
        cookMinutes = reading.cookMinutes.map(String.init) ?? ""
        ingredients = reading.ingredients.map { Line(text: $0) }
        steps = reading.steps.map { Step(text: $0) }
    }
}

/// OWNER REVIEW. Android has the same words.
nonisolated enum RecipePagesText {
    static let withAI = "Take a picture of every page or side, in order. AI reads them together as one recipe, and you can check it before saving."
    static let onDevice = "Take a picture of every page or side, in order. They're read together on this device; nothing is sent. Check what was read before saving."
    static let full = "That's the most pages one recipe can have."
    static let cut = "Only the first \(RecipePages.most) pages were kept."
    static let notOpened = "That couldn't be opened. Try another picture or file."
    static let nothingRead = "No recipe could be read from that. Try clearer pictures, or paste the text."

    static func note(_ reading: RecipePagesReading) -> String {
        ["Read with AI. Check it before saving.",
         reading.titlePrinted ? nil : "The name wasn't on the pages, so this one is a suggestion.",
         reading.unclear ? "Some of it couldn't be read, so check that nothing is missing." : nil].compactMap { $0 }.joined(separator: " ")
    }

    /// Why the phone read them after all.
    static func fallback(_ error: any Error) -> String {
        switch error as? AskFailure {
        case .limitReached: "You've used this month's AI recipe readings, so your phone read these pages. Check everything."
        case .unreachable: "There's no connection, so your phone read these pages. Check everything."
        default: "The AI couldn't read these pages, so your phone did. Check everything."
        }
    }
}

@MainActor @Observable
final class RecipePages {
    nonisolated struct Page: Identifiable, Sendable {
        let id = UUID()
        /// Upright, at most 2,000 pixels on its longest side.
        let image: UIImage
        /// A PDF page's own words.
        var text: String?
    }

    struct Draft {
        var form: RecipeForm
        var note: String?
    }

    nonisolated static let most = 6

    private(set) var pages: [Page] = []
    /// More were picked than fit.
    private(set) var wasCut = false
    /// Nil until the server has said.
    private(set) var status: AskStatus?

    @ObservationIgnored private let client: @MainActor () -> AskClient?
    @ObservationIgnored private let account: @MainActor () -> String?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let paint: @MainActor (UIImage, _ maxBytes: Int) async throws -> Data
    @ObservationIgnored private let words: @MainActor (UIImage) async -> String?

    init(client: @escaping @MainActor () -> AskClient? = { AskHome.client() },
         account: @escaping @MainActor () -> String? = { SupabaseManager.shared.currentUserId }, defaults: UserDefaults = .standard,
         paint: @escaping @MainActor (UIImage, Int) async throws -> Data = { image, size in
             try await PhotoRedaction.scan(image: image, maxBytes: size) { $0.jpeg }
         },
         words: @escaping @MainActor (UIImage) async -> String? = { image in
             guard let bitmap = image.cgImage else { return nil }
             return await InboxOCR.recognize(cgImage: bitmap, blocks: true)
         }) {
        (self.client, self.account, self.defaults, self.paint, self.words) = (client, account, defaults, paint, words)
    }

    // MARK: The pages

    var room: Int { Self.most - pages.count }

    /// `total`: how many there were, when not all of them were opened.
    func add(_ found: [Page], of total: Int? = nil) {
        wasCut = (total ?? found.count) > room
        pages += found.prefix(room)
    }

    func remove(_ id: UUID) {
        pages.removeAll { $0.id == id }
        wasCut = false
    }

    func swap(_ a: Int, _ b: Int) { pages.swapAt(a, b) }

    // MARK: Reading

    var usesAI: Bool { status?.available == true }
    /// The AI notice comes first.
    var needsNotice: Bool { usesAI && AIScanNotice.needed(accountID: account(), defaults: defaults) }

    func refresh() async { if let client = client() { status = try? await client.recipeStatus() } }

    func acceptNotice() {
        if let account = account() { AIScanNotice.accept(accountID: account, defaults: defaults) }
    }

    /// The pages as one recipe; nil when there is nothing to read on them. Only once the notice has been accepted, unless
    /// `onDevice`.
    func read(onDevice: Bool = false) async -> Draft? {
        var note: String?
        if usesAI, !onDevice {
            do {
                return try await readWithAI().map { Draft(form: RecipeForm($0), note: RecipePagesText.note($0)) }
            } catch {
                note = RecipePagesText.fallback(error)
            }
        }
        var found: [String] = []
        for page in pages where !Task.isCancelled {
            if let text = page.text { found.append(text) } else if let text = await words(page.image) { found.append(text) }
        }
        return found.isEmpty ? nil : Draft(form: RecipeForm(RecipeTextDraft.read(found.joined(separator: "\n"))), note: note)
    }

    /// Nil when no page has any words. One picture that can't be painted keeps all of them on the phone.
    private func readWithAI() async throws -> RecipePagesReading? {
        guard let client = client(), let status else { throw AskFailure.unavailable }
        if !status.consent { self.status = try await client.recipeConsent(version: status.consentVersion) }
        let size = min(1_000_000, 4_800_000 / max(1, pages.count))
        var pictures: [Data] = []
        for page in pages {
            do { pictures.append(try await paint(page.image, size)) } catch PhotoRedactionFailure.noText { continue }
        }
        return pictures.isEmpty ? nil : try await client.recipe(pictures: pictures)
    }

    // MARK: Opening pictures and files

    /// Upright and small enough to hold several.
    nonisolated static func page(_ image: UIImage) -> Page? {
        guard let bitmap = image.cgImage else { return nil }
        return UIImage(cgImage: bitmap, scale: 1, orientation: image.imageOrientation).redactionBitmap().map { Page(image: UIImage(cgImage: $0)) }
    }

    /// A picture, or up to `most` of a PDF's pages, and how many there were. Empty when it can't be opened.
    @concurrent nonisolated static func pages(ofFile url: URL) async -> (pages: [Page], total: Int) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard !InboxCaptureTemp.isTooLarge(url) else { return ([], 0) }
        guard let document = PDFDocument(url: url) else {
            return InboxOCR.copy(ofImageAt: url, longestSide: 2_000).map { ([Page(image: UIImage(cgImage: $0))], 1) } ?? ([], 0)
        }
        guard !document.isLocked else { return ([], 0) }
        let pages = (0..<min(document.pageCount, most)).compactMap { index -> Page? in
            guard let page = document.page(at: index), let image = InboxOCR.renderedPage(page) else { return nil }
            let text = page.string.flatMap { BookingPDFText.isUsable($0) ? $0 : nil }
            return Page(image: UIImage(cgImage: image), text: text)
        }
        return (pages, document.pageCount)
    }
}

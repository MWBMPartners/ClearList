//
//  RecipePagesTests.swift
//  ClearlistTests
//
//  A recipe read from pictures of its pages (android/docs/API_CONTRACT.md §21): the pages, the agreement, what is sent, and the
//  phone's own reading when the AI can't. Made-up recipes only.
//

import Foundation
import Testing
import UIKit
@testable import Clearlist

@MainActor @Suite struct RecipePagesTests {
    private static let pie: [String: Any] = [
        "title": "Leek pie", "title_printed": true, "servings": 2, "prep_minutes": 15, "cook_minutes": NSNull(),
        "ingredients": ["2 leeks", "400 g potatoes"], "steps": ["Fry the leeks for 8 minutes.", "Bake."], "unclear": false,
    ]

    /// Pages, a server and an account of their own. `painted`: what painting each page does, by its order.
    @MainActor private final class Rig {
        let stub = StubAsk()
        let defaults = UserDefaults(suiteName: "RecipePagesTests.\(UUID().uuidString)")!
        var painted: [PhotoRedactionFailure?] = []
        var sizes: [Int] = []
        var words = ["Leek pie\nIngredients\n2 leeks", "Method\n1. Fry the leeks."]
        lazy var pages = RecipePages(client: { [stub] in AskClient(transport: stub) }, account: { "ada" }, defaults: defaults,
                                     paint: { [unowned self] _, size in
                                         sizes.append(size)
                                         if painted.indices.contains(sizes.count - 1), let failure = painted[sizes.count - 1] { throw failure }
                                         return Data([UInt8(sizes.count)])
                                     }, words: { [unowned self] _ in words.isEmpty ? nil : words.removeFirst() })

        init(consent: Bool = true, available: Bool = true, recipe: [String: Any] = RecipePagesTests.pie, pages count: Int = 2) {
            stub.on("recipe_status", ["available": available, "consent": consent, "consent_version": 1])
            stub.on("recipe_consent", ["available": true, "consent": true, "consent_version": 1])
            stub.on("recipe", ["recipe": recipe])
            pages.add((0..<count).map { _ in RecipePages.Page(image: UIImage()) })
        }

        var ops: [String] { stub.ops }
    }

    @Test func pagesAreHeldInOrderAndUpToSix() {
        let pages = Rig(pages: 0).pages
        let made = (0..<8).map { _ in RecipePages.Page(image: UIImage()) }
        pages.add(Array(made.prefix(2)))
        #expect(pages.room == 4 && !pages.wasCut)
        pages.swap(0, 1)
        #expect(pages.pages.map(\.id) == [made[1].id, made[0].id])
        pages.add(Array(made.dropFirst(2)))
        #expect(pages.pages.count == 6 && pages.room == 0 && pages.wasCut)
        pages.remove(made[1].id)
        #expect(pages.pages.first?.id == made[0].id && pages.room == 1 && !pages.wasCut)
        // A long PDF, of which only the pages that fit were opened.
        pages.add([made[7]], of: 12)
        #expect(pages.room == 0 && pages.wasCut)
    }

    @Test func thePagesAreReadTogetherOnceAgreedTo() async throws {
        let rig = Rig(consent: false)
        await rig.pages.refresh()
        #expect(rig.pages.usesAI && rig.pages.needsNotice)
        rig.pages.acceptNotice()
        #expect(!rig.pages.needsNotice)
        let draft = try #require(await rig.pages.read())
        #expect(draft.form.title == "Leek pie" && draft.form.servings == "2" && draft.form.prepMinutes == "15" && draft.form.cookMinutes == "")
        #expect(draft.form.ingredients.map(\.text) == ["2 leeks", "400 g potatoes"] && draft.form.steps.count == 2)
        #expect(draft.note == "Read with AI. Check it before saving.")
        #expect(rig.ops == ["recipe_status", "recipe_consent", "recipe"])
        #expect(rig.stub.bodies[1]["version"] as? Int == 1)
        #expect(rig.stub.bodies[2]["pictures"] as? [String] == [Data([1]).base64EncodedString(), Data([2]).base64EncodedString()])
        #expect(rig.sizes == [1_000_000, 1_000_000])
        // Agreed already: it isn't sent again, and each reading is its own request.
        _ = await rig.pages.read()
        #expect(rig.ops.count { $0 == "recipe_consent" } == 1)
        #expect(Set(rig.stub.bodies.compactMap { $0["unit"] as? String }).count == 2)
    }

    @Test func sixPagesShareTheRequest() async {
        let rig = Rig(pages: 6)
        await rig.pages.refresh()
        _ = await rig.pages.read()
        #expect(rig.sizes == Array(repeating: 800_000, count: 6))
    }

    @Test func whatTheAIWasNotSureOfIsSaid() async {
        let rig = Rig(recipe: Self.pie.merging(["title_printed": false, "unclear": true]) { _, new in new })
        await rig.pages.refresh()
        let note = await rig.pages.read()?.note
        #expect(note?.contains("this one is a suggestion") == true && note?.contains("couldn't be read") == true)
    }

    @Test func aPageWithNoWordsIsLeftOutAndNoneMeansNothingIsSent() async {
        let rig = Rig()
        await rig.pages.refresh()
        rig.painted = [.noText]
        #expect(await rig.pages.read() != nil)
        #expect((rig.stub.bodies.last?["pictures"] as? [String])?.count == 1)
        let blank = Rig()
        await blank.pages.refresh()
        blank.painted = [.noText, .noText]
        #expect(await blank.pages.read() == nil)
        #expect(!blank.ops.contains("recipe"))
    }

    @Test func whenTheAICannotThePhoneReadsThemAndSaysWhy() async throws {
        // A picture that can't be painted keeps every one on the phone.
        let unpainted = Rig()
        await unpainted.pages.refresh()
        unpainted.painted = [nil, .boxNotFound]
        let own = try #require(await unpainted.pages.read())
        #expect(!unpainted.ops.contains("recipe"))
        #expect(own.form.title == "Leek pie" && own.form.ingredients.map(\.text) == ["2 leeks"] && own.form.steps.map(\.text) == ["Fry the leeks."])
        #expect(own.note == RecipePagesText.fallback(PhotoRedactionFailure.boxNotFound))
        #expect(unpainted.pages.pages.count == 2)

        let spent = Rig()
        await spent.pages.refresh()
        spent.stub.replies["recipe"] = [(429, ["code": "limit_reached"])]
        #expect(await spent.pages.read()?.note?.contains("this month's") == true)

        let offline = Rig()
        await offline.pages.refresh()
        offline.stub.offline = true
        #expect(await offline.pages.read()?.note?.contains("no connection") == true)
    }

    @Test func onThisDeviceNothingIsSent() async {
        let off = Rig(available: false)
        await off.pages.refresh()
        #expect(!off.pages.usesAI && !off.pages.needsNotice)
        let read = await off.pages.read()
        #expect(read != nil && read?.note == nil && off.ops == ["recipe_status"] && off.sizes.isEmpty)
        let chosen = Rig()
        await chosen.pages.refresh()
        #expect(await chosen.pages.read(onDevice: true)?.note == nil)
        #expect(chosen.ops == ["recipe_status"])
        // Nothing to read at all.
        chosen.words = []
        #expect(await chosen.pages.read(onDevice: true) == nil)
    }

    @Test func picturesAndPDFPagesOpen() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let bounds = CGRect(x: 0, y: 0, width: 300, height: 400)
        let photo = folder.appendingPathComponent("card.jpg")
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        try UIGraphicsImageRenderer(size: CGSize(width: 3_000, height: 4_000), format: format).jpegData(withCompressionQuality: 0.5) { $0.fill(CGRect(x: 0, y: 0, width: 9, height: 9)) }.write(to: photo)
        let opened = await RecipePages.pages(ofFile: photo)
        #expect(opened.total == 1 && opened.pages.first?.image.size == CGSize(width: 1_500, height: 2_000))
        let pdf = folder.appendingPathComponent("book.pdf")
        try UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            for page in 1...7 {
                context.beginPage()
                "Page \(page) of a made-up recipe book, with enough words on it to be read as they are printed here."
                    .draw(in: bounds, withAttributes: [.font: UIFont.systemFont(ofSize: 18)])
            }
        }.write(to: pdf)
        let book = await RecipePages.pages(ofFile: pdf)
        #expect(book.total == 7 && book.pages.count == 6 && book.pages[1].text?.contains("Page 2") == true)
        let other = folder.appendingPathComponent("notes.jpg")
        try Data("not a picture".utf8).write(to: other)
        #expect(await RecipePages.pages(ofFile: other).pages.isEmpty)
    }
}

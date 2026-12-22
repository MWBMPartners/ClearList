//
//  RecipePageTests.swift
//  ClearlistTests
//
//  What a recipe's page asks of other people's servers, and what it says about where a link goes.
//

import CoreGraphics
import Foundation
import Testing
@testable import Clearlist

private actor Fetches {
    private(set) var urls: [String] = []
    func add(_ url: String) { urls.append(url) }
}

@MainActor
@Suite struct RecipePageTests {
    private let url = "https://pictures.example/cake.jpg"

    @Test func aLinkIsNamedByItsRealHostNotTheAuthorsName() {
        func link(_ url: String) -> String? {
            var source = RecipeDocument.Source()
            source.url = url
            source.site = "BBC Good Food"
            return RecipePage.sourceLink(source)?.host
        }
        #expect(link("https://evil.example/cake") == "evil.example")
        #expect(link("https://bbcgoodfood.com@evil.example/cake") == nil)
        #expect(link("ftp://evil.example/cake") == nil)
    }

    @Test func someoneElsesPictureWaitsForATap() async {
        let fetches = Fetches()
        let picture = RecipePicture(url: url, ownRecipe: false) { await fetches.add($0); return nil }
        await picture.appeared()
        #expect(await fetches.urls.isEmpty)
        await picture.load()
        await picture.load()
        #expect(await fetches.urls == [url])
    }

    @Test func aPersonsOwnPictureLoadsAtOnce() async {
        let fetches = Fetches()
        let picture = RecipePicture(url: url, ownRecipe: true) { await fetches.add($0); return nil }
        await picture.appeared()
        #expect(await fetches.urls == [url])
    }
}

/// Security review 2, F3 and F6.
struct RecipeFetchLimitTests {
    /// A page's picture address is the page's word: no recipe screen may hand it to the system's loader, which has no cap.
    @Test func recipeScreensLoadPicturesThroughTheCappedLoader() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        for file in ["ViewsRecipeImportSheet.swift", "ViewsRecipePage.swift"] {
            let source = try String(contentsOf: app.appending(path: file), encoding: .utf8)
            #expect(!source.contains("AsyncImage("), "\(file)")
        }
    }

    @Test(.timeLimit(.minutes(1))) func aPageThatNeverEndsIsStoppedAtTheCap() async {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [EndlessPage.self]
        await #expect {
            _ = try await RecipeImportService.fetchHTML(from: "https://example.com/soup", configuration: configuration)
        } throws: { error in
            if case RecipeImportError.parsingFailed = error { true } else { false }
        }
    }
}

/// Six mebibytes with no length named, and then no end.
private nonisolated final class EndlessPage: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard let url = request.url,
              let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                             headerFields: ["Content-Type": "text/html"]) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        for _ in 0..<96 { client?.urlProtocol(self, didLoad: Data(repeating: 32, count: 64 * 1024)) }
    }
    override func stopLoading() {}
}

/// Security review 2, F5.
@MainActor struct ShoppingNoticeTests {
    @Test func aSharedListSaysWhatOthersWillSee() {
        #expect(ShoppingSheet.sharedNotice(shared: false, fromRecipe: true) == nil)
        #expect(ShoppingSheet.sharedNotice(shared: true, fromRecipe: true)
            == "Others on this list will see these changes, and the recipe's name.")
        #expect(ShoppingSheet.sharedNotice(shared: true, fromRecipe: false) == "Others on this list will see these changes.")
    }
}

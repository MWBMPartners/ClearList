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

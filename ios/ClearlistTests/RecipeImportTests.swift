//
//  RecipeImportTests.swift
//  ClearlistTests
//
//  Recipe import (IOS-T31): the SSRF guard on the host, the redirect guard, the JSON-LD blocks found in a page and
//  read as a recipe, and ISO 8601 durations. Nothing here reaches the network.
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct RecipeImportTests {
    // MARK: The host guard

    @Test func loopbackPrivateLinkLocalAndMetadataHostsAreRefused() {
        let refused = [
            "localhost", "LOCALHOST", "", "printer.local", "db.internal", "Router.LOCAL", "intranet",
            "127.0.0.1", "127.255.255.254", "0.0.0.0", "0.1.2.3",
            "10.0.0.1", "10.255.255.255",
            "172.16.0.1", "172.20.5.5", "172.31.255.255",
            "192.168.0.1", "192.168.1.254",
            "169.254.169.254", "169.254.0.1",
            "100.64.0.1", "100.127.255.255",
            "224.0.0.1", "240.0.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "FE80::1", "fe9a::1", "fea0::1", "febf::1", "fc00::1", "fd00::1", "FD12:3456::1",
            "ff02::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:169.254.169.254", "::ffff:7f00:1",
            "localhost.", "printer.local.", "metadata.google.internal.", "intranet.",
        ]
        for host in refused {
            #expect(!RecipeImportService.isPublicHost(host), "\(host) must be refused")
        }
    }

    @Test func publicHostsAreAllowed() {
        let allowed = [
            "example.com", "www.bbcgoodfood.com", "recipes.co.uk", "8.8.8.8", "1.1.1.1",
            "172.15.0.1", "172.32.0.1", "11.0.0.1", "192.169.0.1", "169.253.1.1", "128.0.0.1",
            "2001:4860:4860::8888", "2606:4700::1111",
        ]
        for host in allowed {
            #expect(RecipeImportService.isPublicHost(host), "\(host) must be allowed")
        }
    }

    @Test func theGuardReadsTheHostOfARealURL() throws {
        // `URL.host` drops the brackets of an IPv6 literal, which is the form the guard sees.
        #expect(try #require(URL(string: "https://[::1]/recipe")).host == "::1")
        for link in ["https://[::1]/r", "https://127.0.0.1/r", "https://10.1.2.3:8443/r", "https://169.254.169.254/latest/meta-data",
                     "https://[fd00::1]/r", "https://LocalHost/r"] {
            let host = try #require(URL(string: link)?.host)
            #expect(!RecipeImportService.isPublicHost(host), "\(link)")
        }
    }

    @Test func importRefusesAnUnsafeAddressBeforeAnyRequest() async {
        for link in ["http://example.com/r", "ftp://example.com/r", "https://localhost/r", "https://169.254.169.254/latest",
                     "https://192.168.1.1/r", "file:///etc/passwd", "not a url", "",
                     "https://localhost./x.png", "https://printer.local./x.png",
                     "https://metadata.google.internal./x.png", "https://intranet./x.png"] {
            do {
                _ = try await RecipeImportService.importRecipe(from: link)
                Issue.record("\(link) must be refused")
            } catch RecipeImportError.invalidURL {
            } catch {
                Issue.record("\(link): \(error)")
            }
        }
    }

    // MARK: The redirect guard

    /// What the delegate answers for a redirect to `target`: the request to follow, or nil when it is cancelled.
    /// Names resolve to a public address so the test never asks the real resolver.
    private func redirect(to target: String, guard redirectGuard: RecipeRedirectGuard = RecipeRedirectGuard(resolver: PublicRecipeResolver())) throws -> URLRequest? {
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        let origin = try #require(URL(string: "https://example.com/recipe"))
        let task = session.dataTask(with: origin)   // never resumed: no request is made
        let response = try #require(HTTPURLResponse(url: origin, statusCode: 302, httpVersion: nil,
                                                    headerFields: ["Location": target]))
        let requestURL = URL(string: target, relativeTo: origin)?.absoluteURL ?? origin
        let request = URLRequest(url: requestURL)
        var answer: URLRequest?
        var answered = false
        redirectGuard.urlSession(session, task: task, willPerformHTTPRedirection: response, newRequest: request) {
            answer = $0
            answered = true
        }
        #expect(answered, "the guard always answers")
        return answer
    }

    @Test func aRedirectToAPublicHttpsHostIsFollowed() throws {
        #expect(try redirect(to: "https://www.example.org/recipe")?.url?.absoluteString == "https://www.example.org/recipe")
    }

    @Test func aRedirectToAnUnsafeTargetIsCancelled() throws {
        for target in ["http://example.org/recipe", "https://127.0.0.1/admin", "https://169.254.169.254/latest/meta-data",
                       "https://10.0.0.5/r", "https://192.168.0.1/r", "https://localhost/r", "https://[::1]/r",
                       "https://[::ffff:127.0.0.1]/r", "https://nas.local/r", "ftp://example.org/r"] {
            #expect(try redirect(to: target) == nil, "\(target) must be cancelled")
        }
    }

    @Test func aRelativeRedirectIsResolvedAgainstTheCurrentURL() throws {
        #expect(try redirect(to: "/soup")?.url?.absoluteString == "https://example.com/soup")
    }

    // MARK: JSON-LD in a page

    @Test func everyLdJsonScriptIsFoundAndOthersAreIgnored() {
        let html = """
        <html><head>
        <script type="text/javascript">var a = 1;</script>
        <script type="application/ld+json">{"@type":"WebSite"}</script>
        <SCRIPT data-x="1" TYPE='application/ld+json' id="r">
          {"@type":"Recipe","name":"Soup"}
        </SCRIPT>
        <script type="application/ld+json">   </script>
        </head></html>
        """
        let blocks = RecipeImportService.extractJSONLD(from: html)
        #expect(blocks == [#"{"@type":"WebSite"}"#, #"{"@type":"Recipe","name":"Soup"}"#])
        #expect(RecipeImportService.extractJSONLD(from: "<html>no data</html>").isEmpty)
        #expect(RecipeImportService.extractJSONLD(from: "").isEmpty)
    }

    private let soup = #"{"@type":"Recipe","name":"Soup","recipeIngredient":["1 onion","2 carrots"],"recipeInstructions":["Chop","Boil"]}"#

    @Test func aRecipeObjectIsRead() throws {
        let recipe = try #require(RecipeImportService.parseRecipeFromJSONLD(soup, sourceURL: "https://example.com/soup"))
        #expect(recipe.name == "Soup" && recipe.ingredients == ["1 onion", "2 carrots"] && recipe.instructions == ["Chop", "Boil"])
        #expect(recipe.sourceURL == "https://example.com/soup")
        #expect(recipe.imageURL == nil && recipe.servings == nil && recipe.prepTime == nil && recipe.cookTime == nil)
    }

    @Test func aRecipeInsideAGraphOrAnArrayIsFound() throws {
        let graph = #"{"@context":"https://schema.org","@graph":[{"@type":"WebPage"},"# + soup + "]}"
        #expect(RecipeImportService.parseRecipeFromJSONLD(graph, sourceURL: "u")?.name == "Soup")
        #expect(RecipeImportService.parseRecipeFromJSONLD("[" + #"{"@type":"Person"},"# + soup + "]", sourceURL: "u")?.name == "Soup")
        let typed = #"{"@type":["Thing","Recipe"],"name":"Stew","recipeIngredient":["beef"]}"#
        #expect(RecipeImportService.parseRecipeFromJSONLD(typed, sourceURL: "u")?.name == "Stew")
    }

    @Test func notARecipeIsNil() {
        for json in [#"{"@type":"WebSite","name":"x"}"#, #"{"@type":"Recipe","recipeIngredient":["a"]}"#,
                     #"{"@type":"Recipe","name":"No ingredients","recipeIngredient":[]}"#, #"{"name":"no type"}"#,
                     "not json", "", "42", "[]"] {
            #expect(RecipeImportService.parseRecipeFromJSONLD(json, sourceURL: "u") == nil, "\(json)")
        }
    }

    @Test func imagesYieldsInstructionsAndTimesAreReadInEveryShape() throws {
        func parse(_ extra: String) throws -> ParsedRecipe {
            let json = #"{"@type":"Recipe","name":"X","recipeIngredient":["a"],"# + extra + "}"
            return try #require(RecipeImportService.parseRecipeFromJSONLD(json, sourceURL: "u"))
        }
        #expect(try parse(#""image":"https://i/a.jpg""#).imageURL == "https://i/a.jpg")
        #expect(try parse(#""image":{"url":"https://i/b.jpg"}"#).imageURL == "https://i/b.jpg")
        #expect(try parse(#""image":["https://i/c.jpg","https://i/d.jpg"]"#).imageURL == "https://i/c.jpg")
        #expect(try parse(#""image":[{"url":"https://i/e.jpg"}]"#).imageURL == "https://i/e.jpg")
        #expect(try parse(#""recipeYield":"4 servings""#).servings == "4 servings")
        #expect(try parse(#""recipeYield":["6","6 portions"]"#).servings == "6")
        #expect(try parse(#""recipeYield":8"#).servings == "8")
        #expect(try parse(#""recipeInstructions":"Mix it all""#).instructions == ["Mix it all"])
        #expect(try parse(#""recipeInstructions":[{"@type":"HowToStep","text":"Mix"},{"name":"Bake"},{"x":1}]"#).instructions == ["Mix", "Bake"])
        let timed = try parse(#""prepTime":"PT15M","cookTime":"PT1H30M""#)
        #expect(timed.prepTime == "15m" && timed.cookTime == "1h 30m")
    }

    // MARK: ISO 8601 durations

    @Test func isoDurationsReadAsHoursAndMinutes() {
        let format = RecipeImportService.formatISODuration
        #expect(format("PT30M") == "30m")
        #expect(format("PT1H") == "1h")
        #expect(format("PT1H30M") == "1h 30m")
        #expect(format("PT1H15M") == "1h 15m")
        #expect(format("PT90M") == "90m")
        #expect(format("PT2H0M") == "2h")
        #expect(format("PT0M") == nil && format("PT") == nil)
        #expect(format("PT45S") == nil, "seconds alone are dropped")
        // Anything else is passed through as the page wrote it; nil stays nil.
        #expect(format("1 hour") == "1 hour" && format("P1DT2H") == "P1DT2H" && format("") == "")
        #expect(format(nil) == nil)
    }
}

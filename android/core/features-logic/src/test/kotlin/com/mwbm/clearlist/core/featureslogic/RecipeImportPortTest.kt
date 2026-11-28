package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `RecipeImportTests` (RecipeImportTests.swift, IOS-T31), the pure half: the SSRF guard on the host
 * ([RecipeImport.isPublicHost], iOS `RecipeImportService.isPublicHost`), the JSON-LD blocks found in a page and read as a recipe,
 * and ISO 8601 durations. The guard on a real URL, the redirect guard and the fetch are RecipeRedirectPortTest's (core:data).
 */
class RecipeImportPortTest {
    // The host guard

    @Test
    fun loopbackPrivateLinkLocalAndMetadataHostsAreRefused() {
        val refused =
            listOf(
                "localhost",
                "LOCALHOST",
                "",
                "printer.local",
                "db.internal",
                "Router.LOCAL",
                "127.0.0.1",
                "127.255.255.254",
                "0.0.0.0",
                "0.1.2.3",
                "10.0.0.1",
                "10.255.255.255",
                "172.16.0.1",
                "172.20.5.5",
                "172.31.255.255",
                "192.168.0.1",
                "192.168.1.254",
                "169.254.169.254",
                "169.254.0.1",
                "::1",
                "fe80::1",
                "FE80::1",
                "fe9a::1",
                "fea0::1",
                "febf::1",
                "fc00::1",
                "fd00::1",
                "FD12:3456::1",
            )
        for (host in refused) assertFalse(RecipeImport.isPublicHost(host), "$host must be refused")
    }

    @Test
    fun publicHostsAreAllowed() {
        val allowed =
            listOf(
                "example.com",
                "www.bbcgoodfood.com",
                "recipes.co.uk",
                "8.8.8.8",
                "1.1.1.1",
                "172.15.0.1",
                "172.32.0.1",
                "11.0.0.1",
                "192.169.0.1",
                "169.253.1.1",
                "128.0.0.1",
                "2001:4860:4860::8888",
                "2606:4700::1111",
            )
        for (host in allowed) assertTrue(RecipeImport.isPublicHost(host), "$host must be allowed")
    }

    // JSON-LD in a page

    @Test
    fun everyLdJsonScriptIsFoundAndOthersAreIgnored() {
        val html =
            """
            <html><head>
            <script type="text/javascript">var a = 1;</script>
            <script type="application/ld+json">{"@type":"WebSite"}</script>
            <SCRIPT data-x="1" TYPE='application/ld+json' id="r">
              {"@type":"Recipe","name":"Soup"}
            </SCRIPT>
            <script type="application/ld+json">   </script>
            </head></html>
            """.trimIndent()
        assertEquals(listOf("""{"@type":"WebSite"}""", """{"@type":"Recipe","name":"Soup"}"""), RecipeImport.extractJsonLd(html))
        assertTrue(RecipeImport.extractJsonLd("<html>no data</html>").isEmpty())
        assertTrue(RecipeImport.extractJsonLd("").isEmpty())
    }

    private val soup =
        """{"@type":"Recipe","name":"Soup","recipeIngredient":["1 onion","2 carrots"],"recipeInstructions":["Chop","Boil"]}"""

    @Test
    fun aRecipeObjectIsRead() {
        val recipe = assertNotNull(RecipeImport.parseRecipeFromJsonLd(soup, "https://example.com/soup"))
        assertTrue(
            recipe.name == "Soup" && recipe.ingredients == listOf("1 onion", "2 carrots") && recipe.instructions == listOf("Chop", "Boil"),
        )
        assertEquals("https://example.com/soup", recipe.sourceUrl)
        assertTrue(recipe.imageUrl == null && recipe.servings == null && recipe.prepTime == null && recipe.cookTime == null)
    }

    @Test
    fun aRecipeInsideAGraphOrAnArrayIsFound() {
        val graph = """{"@context":"https://schema.org","@graph":[{"@type":"WebPage"},$soup]}"""
        assertEquals("Soup", RecipeImport.parseRecipeFromJsonLd(graph, "u")?.name)
        assertEquals("Soup", RecipeImport.parseRecipeFromJsonLd("""[{"@type":"Person"},$soup]""", "u")?.name)
        val typed = """{"@type":["Thing","Recipe"],"name":"Stew","recipeIngredient":["beef"]}"""
        assertEquals("Stew", RecipeImport.parseRecipeFromJsonLd(typed, "u")?.name)
    }

    @Test
    fun notARecipeIsNil() {
        for (json in listOf(
            """{"@type":"WebSite","name":"x"}""",
            """{"@type":"Recipe","recipeIngredient":["a"]}""",
            """{"@type":"Recipe","name":"No ingredients","recipeIngredient":[]}""",
            """{"name":"no type"}""",
            "not json",
            "",
            "42",
            "[]",
        )) {
            assertNull(RecipeImport.parseRecipeFromJsonLd(json, "u"), json)
        }
    }

    @Test
    fun imagesYieldsInstructionsAndTimesAreReadInEveryShape() {
        fun parse(extra: String): ParsedRecipe =
            assertNotNull(
                RecipeImport.parseRecipeFromJsonLd("""{"@type":"Recipe","name":"X","recipeIngredient":["a"],$extra}""", "u"),
                extra,
            )
        assertEquals("https://i/a.jpg", parse(""""image":"https://i/a.jpg"""").imageUrl)
        assertEquals("https://i/b.jpg", parse(""""image":{"url":"https://i/b.jpg"}""").imageUrl)
        assertEquals("https://i/c.jpg", parse(""""image":["https://i/c.jpg","https://i/d.jpg"]""").imageUrl)
        assertEquals("https://i/e.jpg", parse(""""image":[{"url":"https://i/e.jpg"}]""").imageUrl)
        assertEquals("4 servings", parse(""""recipeYield":"4 servings"""").servings)
        assertEquals("6", parse(""""recipeYield":["6","6 portions"]""").servings)
        assertEquals("8", parse(""""recipeYield":8""").servings)
        assertEquals(listOf("Mix it all"), parse(""""recipeInstructions":"Mix it all"""").instructions)
        assertEquals(
            listOf("Mix", "Bake"),
            parse(""""recipeInstructions":[{"@type":"HowToStep","text":"Mix"},{"name":"Bake"},{"x":1}]""").instructions,
        )
        val timed = parse(""""prepTime":"PT15M","cookTime":"PT1H30M"""")
        assertTrue(timed.prepTime == "15m" && timed.cookTime == "1h 30m")
    }

    // ISO 8601 durations

    @Test
    fun isoDurationsReadAsHoursAndMinutes() {
        val format = RecipeImport::formatIsoDuration
        assertEquals("30m", format("PT30M"))
        assertEquals("1h", format("PT1H"))
        assertEquals("1h 30m", format("PT1H30M"))
        assertEquals("1h 15m", format("PT1H15M"))
        assertEquals("90m", format("PT90M"))
        assertEquals("2h", format("PT2H0M"))
        assertTrue(format("PT0M") == null && format("PT") == null)
        assertNull(format("PT45S"), "seconds alone are dropped")
        // Anything else is passed through as the page wrote it; null stays null.
        assertTrue(format("1 hour") == "1 hour" && format("P1DT2H") == "P1DT2H" && format("") == "")
        assertNull(format(null))
    }
}

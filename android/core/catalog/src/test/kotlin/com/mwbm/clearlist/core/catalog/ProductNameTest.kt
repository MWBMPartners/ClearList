package com.mwbm.clearlist.core.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Port of iOS ProductNamingTests: UK receipt lines reduce to the same generic product key as on iOS. */
class ProductNameTest {
    @Test
    fun `same product shares a key across stores`() {
        val cases =
            mapOf(
                "mango" to
                    listOf(
                        "TESCO PERFECTLY RIPE MANGO",
                        "Tesco Finest Mango",
                        "Sainsbury's Mango Each",
                        "ASDA Mango",
                        "Sainsbury's Taste the Difference Mango",
                        "M&S Ripe & Ready Mango",
                        "Aldi Specially Selected Mango",
                        "Lidl Deluxe Mango",
                        "Morrisons The Best Mango",
                        "Essential Waitrose Mango",
                        "Mangoes Loose",
                        "Tesco Mango 2 Pack",
                        "Mango 2 for £3",
                        "Sweet & Juicy Mango",
                        "Mango Clubcard Price",
                    ),
                "semi skimmed milk" to
                    listOf(
                        "S/S MILK 2PT",
                        "Semi Skimmed Milk 4 Pints",
                        "Tesco British Semi-Skimmed Milk 2.272L",
                        "Sainsbury's Semi Skimmed Milk 1 Pint",
                        "JS S/SKIMMED MILK 4PT",
                    ),
                "whole milk" to listOf("Whole Milk 2L", "W/S MILK 4PT", "Asda Whole Milk 1 Pint"),
                "chicken breast" to
                    listOf("Tesco British Chicken Breast 640G", "Sainsbury's British Fresh Chicken Breast Fillets 1kg", "CHKN BRST 300G"),
                "chicken thighs" to listOf("Chicken Thighs", "Asda Chicken Thigh 1kg"),
                "free range eggs" to listOf("Free Range Eggs 12pk", "Large Free Range Eggs 6 Pack", "F/R EGGS"),
                "red pepper" to listOf("Red Pepper Each", "Red Peppers 3 Pack"),
                "bananas" to
                    listOf(
                        "Bananas Loose",
                        "Fairtrade Bananas 5pk",
                        "JS BANANAS",
                        "Banana",
                        "BANANAS LOOSE 0.856 kg @ £0.74/kg",
                        "Co-op Bananas",
                        "Nature's Pick Bananas",
                    ),
                "strawberry yogurt" to listOf("Tesco Strawberry Yoghurts 4x125g", "Strawberry Yogurt"),
                "weetabix" to listOf("WEETABIX 24", "Weetabix 48 Pack"),
                "coca cola" to listOf("Coca Cola 2L", "Coca-Cola 1.5L"),
            )
        for ((key, lines) in cases) {
            for (line in lines) assertEquals(key, ProductName.canonical(line), line)
        }
    }

    @Test
    fun `different products keep different keys`() {
        listOf(
            "Mango Chutney 340G" to "Tesco Mango",
            "Semi Skimmed Milk 4 Pints" to "Whole Milk 2L",
            "Skimmed Milk" to "Semi Skimmed Milk",
            "Tesco British Chicken Breast 640G" to "Chicken Thighs",
            "Red Pepper Each" to "Green Pepper",
            "Smoked Back Bacon 300g" to "Unsmoked Back Bacon 300g",
            "Free Range Eggs 12pk" to "Eggs",
            "Organic Bananas" to "Bananas Loose",
            "Sweet Potatoes 1kg" to "Potatoes 2.5kg",
            "Hovis Soft White Bread 800G" to "Kingsmill 50/50",
            "Coca Cola 2L" to "Coca-Cola Zero 1.75L",
            "Walkers Ready Salted 6x25g" to "Walkers Salt & Vinegar 6x25g",
            "Strawberry Yogurt" to "Greek Yogurt",
            "Fillet Steak" to "Steak",
            "Sweet Chilli Sauce" to "Chilli Sauce",
        ).forEach { (first, second) -> assertNotEquals(ProductName.canonical(first), ProductName.canonical(second), "$first vs $second") }
    }

    @Test
    fun `lines reduce to the generic product`() {
        listOf(
            "Mango Chutney 340G" to "mango chutney",
            "Hovis Soft White Bread 800G" to "hovis soft white bread",
            "Kingsmill 50/50" to "kingsmill 50/50",
            "Walkers Ready Salted 6x25g" to "walkers ready salted",
            "Tesco 2% Fat Greek Style Yogurt 500g" to "2% fat greek yogurt",
            "Beef Mince 5% Fat 500g" to "beef mince 5% fat",
            "Crème Fraîche 300ml" to "creme fraiche",
            "Sweet Potato" to "sweet potatoes",
            "Org Carrots 1kg" to "organic carrots",
            "Vitamin C 1000mg" to "vitamin c",
            "3XL TEE" to "3xl tee",
            "Diet Coke 330ml x 8" to "diet coke",
            "Cookie" to "cookies",
        ).forEach { (raw, key) -> assertEquals(key, ProductName.canonical(raw), raw) }
    }

    @Test
    fun `promotion lines keep a stable key`() {
        assertEquals("clubcard price", ProductName.canonical("CLUBCARD PRICE"))
        assertEquals("clubcard price", ProductName.canonical("Clubcard Price -£0.75"))
        assertEquals("multibuy saving", ProductName.canonical("MULTIBUY SAVING"))
        assertEquals("mango", ProductName.canonical("Was £2.00 Now £1.50 Mango"))
    }

    @Test
    fun `never empty for a real name`() {
        assertEquals("tesco finest", ProductName.canonical("Tesco Finest"))
        assertEquals("500g", ProductName.canonical("500g"))
        assertEquals("£1.50", ProductName.canonical("£1.50"))
        assertEquals("", ProductName.canonical(""))
        assertEquals("", ProductName.canonical(" \n "))
    }

    @Test
    fun `stored keys pass through unchanged`() {
        listOf(
            "TESCO PERFECTLY RIPE MANGO",
            "S/S MILK 2PT",
            "Sweet Potato",
            "Tesco Finest",
            "500g",
            "Banana",
            "Essential Oils",
            "Clubcard Price -£0.75",
            "Kingsmill 50/50",
            "M&S",
            "Cook In Sauce",
        ).forEach { raw ->
            val key = ProductName.canonical(raw)
            assertEquals(key, ProductName.canonical(key), raw)
        }
    }

    @Test
    fun `an exact catalog spelling beats a singular or plural one`() {
        // The catalog has both "Chocolate" (snacks) and "Chocolates" (gifts): each keeps its own key.
        assertEquals("chocolate", ProductName.canonical("Chocolate"))
        assertEquals("milk chocolates", ProductName.canonical("Milk Chocolates"))
    }

    @Test
    fun `unicode spaces and digits are read like iOS`() {
        // A no-break space separates words, as Swift's isWhitespace does.
        assertEquals("semi skimmed milk", ProductName.canonical("Semi Skimmed Milk 4\u00A0Pints"))
        assertEquals("bananas", ProductName.canonical("BANANAS\u00A0LOOSE"))
    }
}

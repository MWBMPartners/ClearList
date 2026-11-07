package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import java.time.Instant
import java.util.UUID

/**
 * The Basket Tracker's gallery, the receipts and baskets tools/ios_gallery_basket.patch stores for iOS's references
 * (its `BasketGallery`, debug builds only): four receipts paid Contactless, each line keyed and styled as iOS stores it
 * (`ProductName.canonical`, `CustomEmojiService.resolve`), and two baskets, Weekly Essentials with the template's ten
 * products and Party with two nobody has bought. The Basket Tracker's screenshots draw them; debug builds can seed them
 * on a device (`ClearlistGallery basket`).
 */
public object BasketGallery {
    private data class Shop(
        val n: Int,
        val store: String,
        val date: String,
        val lines: List<Triple<String, Int, Double>>,
    )

    private val shops =
        listOf(
            Shop(
                1,
                "Tesco",
                "2026-10-27T12:00:00Z",
                listOf(
                    Triple("Milk", 1, 1.55),
                    Triple("Bread", 1, 1.40),
                    Triple("Eggs", 1, 2.40),
                    Triple("Butter", 1, 2.10),
                    Triple("Chicken", 1, 4.75),
                    Triple("Rice", 1, 1.60),
                    Triple("Pasta", 2, 0.95),
                    Triple("Bananas", 1, 0.95),
                    Triple("Onions", 1, 0.89),
                    Triple("Potatoes", 1, 1.20),
                    Triple("Clubcard Price", 1, -0.50),
                ),
            ),
            Shop(
                2,
                "Sainsbury's",
                "2026-10-13T12:00:00Z",
                listOf(
                    Triple("Milk", 1, 1.45),
                    Triple("Bread", 1, 1.35),
                    Triple("Eggs", 1, 2.30),
                    Triple("Chicken", 1, 4.50),
                    Triple("Pasta", 1, 0.85),
                    Triple("Bananas", 1, 1.00),
                    Triple("Orange Juice", 1, 1.85),
                ),
            ),
            Shop(
                3,
                "Tesco",
                "2026-09-15T12:00:00Z",
                listOf(
                    Triple("Milk", 1, 1.35),
                    Triple("Bread", 1, 1.30),
                    Triple("Eggs", 1, 2.20),
                    Triple("Butter", 1, 1.99),
                    Triple("Chicken", 1, 4.40),
                    Triple("Rice", 1, 1.95),
                    Triple("Pasta", 1, 0.90),
                    Triple("Onions", 1, 0.85),
                    Triple("Potatoes", 1, 1.10),
                ),
            ),
            Shop(
                4,
                "Aldi",
                "2026-08-18T12:00:00Z",
                listOf(
                    Triple("Milk", 1, 1.25),
                    Triple("Bread", 1, 1.20),
                    Triple("Eggs", 1, 2.10),
                    Triple("Butter", 1, 1.89),
                    Triple("Rice", 1, 1.85),
                    Triple("Bananas", 1, 0.90),
                    Triple("Potatoes", 1, 1.05),
                ),
            ),
        )

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-" + n.toString().padStart(12, '0'))

    /** The four receipts, newest first: Tesco 27 Oct, Sainsbury's 13 Oct, Tesco 15 Sep, Aldi 18 Aug 2026. */
    public val receipts: List<Receipt> =
        shops.map { shop ->
            val date = Instant.parse(shop.date)
            val items =
                shop.lines.mapIndexed { index, (name, quantity, price) ->
                    val (emoji, category) = ItemEmoji.resolve(name, null)
                    ReceiptItem(
                        id = id(shop.n * 100 + index),
                        name = name,
                        normalizedName = ProductName.canonical(name),
                        emoji = emoji,
                        category = category,
                        quantity = quantity,
                        unitPrice = price,
                        totalPrice = quantity * price,
                    )
                }
            Receipt(
                id = id(shop.n),
                storeName = shop.store,
                receiptDate = date,
                total = CurrencyFormat.sum(items.map { it.totalPrice }),
                paymentMethod = "Contactless",
                createdAt = date,
                items = items,
            )
        }

    /** Weekly Essentials (made 20 Oct 2026): the template's ten products in its order. */
    public val weeklyEssentials: TrackedBasket =
        TrackedBasket(
            id = id(10),
            name = TrackedBasket.WEEKLY_ESSENTIALS_NAME,
            createdAt = Instant.parse("2026-10-20T12:00:00Z"),
            items =
                TrackedBasket.weeklyEssentials.mapIndexed { index, (name, emoji) ->
                    TrackedBasketItem(id(1_000 + index), ProductName.canonical(name), name, emoji)
                },
        )

    /** Party 🎉 (made 1 Oct 2026): crisps and lemonade, on no receipt. */
    public val party: TrackedBasket =
        TrackedBasket(
            id = id(11),
            name = "Party",
            emoji = "🎉",
            createdAt = Instant.parse("2026-10-01T12:00:00Z"),
            items =
                listOf("crisps" to "🍟", "lemonade" to "🍋").mapIndexed { index, (name, emoji) ->
                    TrackedBasketItem(id(1_100 + index), ProductName.canonical(name), name, emoji)
                },
        )

    /** Both baskets, newest first, as the tracker lists them. */
    public val baskets: List<TrackedBasket> = listOf(weeklyEssentials, party)
}

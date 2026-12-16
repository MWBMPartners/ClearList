package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Add Loyalty Card sheet (iOS `AddLoyaltyCardSheet`, ViewsLoyaltyCardsView.swift:168-323) and a card's points. */
class LoyaltyCardFormTest {
    private val tesco = LoyaltyCard.ukTemplates[0]
    private val lidl = LoyaltyCard.ukTemplates[3]

    @Test
    fun `opens as iOS's sheet does - no template, the default points, Save off`() {
        val form = LoyaltyCardForm()
        assertEquals("💳", form.emoji)
        assertEquals("#2DD4BF", form.accentHex)
        assertEquals("Points", form.pointsName)
        assertEquals("1.0", form.pointsPerPound)
        assertEquals("1.0", form.pointValue)
        assertEquals("code128", form.barcodeFormat)
        assertTrue(LoyaltyCard.ukTemplates.none(form::isChosen))
        assertFalse(form.isCustomChosen)
        assertFalse(form.canSave)
    }

    @Test
    fun `a template fills every field it has and is the one ticked`() {
        val form = LoyaltyCardForm(cardNumber = "5012345678900").applying(tesco)
        assertEquals(
            LoyaltyCardForm(
                cardName = "Tesco Clubcard",
                storeName = "Tesco",
                cardNumber = "5012345678900",
                emoji = "🟦",
                accentHex = "#00539F",
                pointsName = "Clubcard Points",
                pointsPerPound = "1.0",
                pointValue = "1.0",
                barcodeFormat = "ean13",
                selectedTemplate = tesco,
            ),
            form,
        )
        assertEquals(listOf(true, false, false, false, false), LoyaltyCard.ukTemplates.map(form::isChosen))
        assertFalse(form.isCustomChosen)
        assertTrue(form.canSave)

        val lidlForm = form.applying(lidl)
        assertEquals("0.0", lidlForm.pointsPerPound)
        assertEquals("0.0", lidlForm.pointValue)
        assertEquals("qr", lidlForm.barcodeFormat)
        assertEquals("0.5", LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[1]).pointValue)
        assertEquals("5.0", LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[2]).pointsPerPound)
    }

    @Test
    fun `Custom clears the template's name, store, emoji and points but keeps its colour, format and the number`() {
        val custom = LoyaltyCardForm(cardNumber = "123").applying(tesco).custom()
        assertEquals(
            LoyaltyCardForm(cardNumber = "123", accentHex = "#00539F", barcodeFormat = "ean13"),
            custom,
        )
        // Ticked only once a name is typed, as iOS draws it.
        assertFalse(custom.isCustomChosen)
        assertTrue(custom.copy(cardName = "Gym").isCustomChosen)
        assertFalse(custom.copy(cardName = "Gym").canSave)
        assertTrue(custom.copy(cardName = "Gym", storeName = " ").canSave)
    }

    @Test
    fun `saves the card as typed, with no number when the field is empty`() {
        val id = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val at = Instant.parse("2026-10-29T12:00:00Z")
        val form = LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[1]).copy(cardNumber = "9826300012345678")
        assertEquals(
            LoyaltyCard(
                id = id,
                cardName = "Sainsbury's Nectar",
                storeName = "Sainsbury's",
                cardNumber = "9826300012345678",
                barcodeFormat = "code128",
                accentColorHex = "#6A0DAD",
                emoji = "🟣",
                pointsName = "Nectar Points",
                pointsPerPound = 1.0,
                pointValue = 0.5,
                createdAt = at,
            ),
            form.card(Locale.UK, id, at),
        )
        val custom = LoyaltyCardForm(cardName = "Gym", storeName = "Gym").card(Locale.UK, id, at)
        assertNull(custom.cardNumber)
        assertEquals("code128", custom.barcodeFormat)
        assertEquals("#2DD4BF", custom.accentColorHex)
        assertEquals(" ", LoyaltyCardForm(cardNumber = " ").card(Locale.UK, id, at).cardNumber)
    }

    @Test
    fun `reads a rate in the user's format, else as Swift's Double does, else 1`() {
        assertEquals(2.5, LoyaltyCardForm.rate("2.5", Locale.UK))
        assertEquals(2.5, LoyaltyCardForm.rate("2,5", Locale.GERMANY))
        assertEquals(2.5, LoyaltyCardForm.rate(" 2.5 ", Locale.UK))
        assertEquals(100.0, LoyaltyCardForm.rate("1e2", Locale.UK))
        assertEquals(16.0, LoyaltyCardForm.rate("0x10", Locale.UK))
        assertEquals(0.0, LoyaltyCardForm.rate("0", Locale.UK))
        assertEquals(10_000.0, LoyaltyCardForm.rate("10000", Locale.UK))
        for (bad in listOf("", "abc", "nan", "inf", "-1", "10000.01", "2f", "1e999")) {
            assertEquals(1.0, LoyaltyCardForm.rate(bad, Locale.UK), bad)
        }
    }

    @Test
    fun `a card's points read as iOS writes them`() {
        val card = LoyaltyCard(cardName = "Nectar", storeName = "Sainsbury's", pointsPerPound = 1.25, pointValue = 0.5)
        assertEquals("1.2", LoyaltyCardPoints.perUnit(card, Locale.UK))
        assertEquals("0.5p", LoyaltyCardPoints.value(card, "GBP"))
        assertEquals("0.5 cents", LoyaltyCardPoints.value(card, "EUR"))
        assertEquals("0.0", LoyaltyCardPoints.perUnit(card.copy(pointsPerPound = 0.0), Locale.UK))
        assertEquals("5.0", LoyaltyCardPoints.perUnit(card.copy(pointsPerPound = 5.0), Locale.UK))
    }

    /** iOS formats the figure in the reader's locale; a person who typed "1,5" sees "1,5" (fresh look 2, FL2-X11). */
    @Test
    fun `the points rate uses the reader's decimal separator`() {
        val card = LoyaltyCard(cardName = "Payback", storeName = "Rewe", pointsPerPound = 1.5)
        assertEquals("1.5", LoyaltyCardPoints.perUnit(card, Locale.UK))
        assertEquals("1,5", LoyaltyCardPoints.perUnit(card, Locale.GERMANY))
        assertEquals("1,5", LoyaltyCardPoints.perUnit(card, Locale.FRANCE))
    }
}

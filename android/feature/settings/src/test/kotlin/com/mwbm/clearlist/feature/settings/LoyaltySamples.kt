package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.util.UUID

/**
 * tools/ios_gallery_loyalty.patch's cards, newest first: Tesco Clubcard with an EAN-13, Sainsbury's Nectar with a
 * Code 128, Lidl Plus with a QR code and a custom Boots Advantage card without a number.
 */
internal object LoyaltySamples {
    private val base = Instant.ofEpochSecond(1_790_000_000)

    val TESCO: LoyaltyCard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000c1"),
            cardName = "Tesco Clubcard",
            storeName = "Tesco",
            cardNumber = "5012345678900",
            barcodeFormat = "ean13",
            accentColorHex = "#00539F",
            emoji = "🟦",
            pointsName = "Clubcard Points",
            pointsPerPound = 1.0,
            pointValue = 1.0,
            createdAt = base.plusSeconds(300),
        )
    val NECTAR: LoyaltyCard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000c2"),
            cardName = "Sainsbury's Nectar",
            storeName = "Sainsbury's",
            cardNumber = "9826300012345678",
            barcodeFormat = "code128",
            accentColorHex = "#6A0DAD",
            emoji = "🟣",
            pointsName = "Nectar Points",
            pointsPerPound = 1.0,
            pointValue = 0.5,
            createdAt = base.plusSeconds(200),
        )
    val LIDL: LoyaltyCard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000c3"),
            cardName = "Lidl Plus",
            storeName = "Lidl",
            cardNumber = "4821773019",
            barcodeFormat = "qr",
            accentColorHex = "#0050AA",
            emoji = "🔵",
            pointsName = "Lidl Plus Coupons",
            pointsPerPound = 0.0,
            pointValue = 0.0,
            createdAt = base.plusSeconds(100),
        )
    val BOOTS: LoyaltyCard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000c4"),
            cardName = "Boots Advantage",
            storeName = "Boots",
            barcodeFormat = "code128",
            accentColorHex = "#2DD4BF",
            emoji = "💳",
            pointsName = "Points",
            pointsPerPound = 4.0,
            pointValue = 1.0,
            createdAt = base,
        )

    val CARDS: List<LoyaltyCard> = listOf(TESCO, NECTAR, LIDL, BOOTS)

    val STATE: LoyaltyCardsState = LoyaltyCardsState(cards = CARDS, loaded = true)
    val EMPTY: LoyaltyCardsState = LoyaltyCardsState(loaded = true)
}

/** Settings ▸ Loyalty Cards pushed, showing [page] (a [LoyaltyCardsPage] of the test's), as tools/ios_gallery_loyalty.patch opens it. */
@Composable
internal fun LoyaltyFrame(
    style: ClearlistStyle,
    dark: Boolean,
    page: @Composable (onBack: () -> Unit) -> Unit,
) {
    SettingsFrame(SettingsSamples.opened(style, dark), page = SettingsPage.LOYALTY_CARDS, subpages = SettingsSubpages(loyaltyCards = page))
}

/** [sheet] over everything, as a sheet over Settings is in the app (a window of its own), with the iPhone's insets. */
@Composable
internal fun OverSettings(
    under: @Composable () -> Unit,
    sheet: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        under()
        CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) { sheet() }
    }
}

package com.mwbm.clearlist.core.designsystem.type

import android.content.Context
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.iosSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The type each style sets (iOS `FontFamily`, `Theme.adjusted`/`size(of:)` and `Font.app`/`.appNumber`). */
@RunWith(AndroidJUnit4::class)
class AppFontTest {
    private val weights =
        listOf(
            FontWeight.Thin,
            FontWeight.ExtraLight,
            FontWeight.Light,
            FontWeight.Normal,
            FontWeight.Medium,
            FontWeight.SemiBold,
            FontWeight.Bold,
            FontWeight.ExtraBold,
            FontWeight.Black,
        )

    /** Port of StyleTests `facesResolveByWeight`. */
    @Test
    fun `faces resolve by weight`() {
        assertEquals("IBMPlexSans-Light", ClearlistFonts.plexSans.face(FontWeight.Light).postScriptName)
        assertEquals("IBMPlexSans-SemiBold", ClearlistFonts.plexSans.face(FontWeight.Bold).postScriptName)
        assertEquals("Manrope-Bold", ClearlistFonts.manrope.face(FontWeight.Black).postScriptName)
        assertEquals("JetBrainsMono-Medium", ClearlistFonts.jetBrainsMono.face(FontWeight.SemiBold).postScriptName)
        assertEquals("DMSans-Regular", ClearlistFonts.dmSans.face(FontWeight.Normal).postScriptName)
    }

    @Test
    fun `every family's faces by weight, as UtilitiesStyle swift lists them`() {
        // UtilitiesStyle.swift:120-132: light, regular, medium, semibold, bold.
        val expected =
            mapOf(
                ClearlistFonts.plexSans to
                    listOf(
                        "IBMPlexSans-Light",
                        "IBMPlexSans-Regular",
                        "IBMPlexSans-Medium",
                        "IBMPlexSans-SemiBold",
                        "IBMPlexSans-SemiBold",
                    ),
                ClearlistFonts.plexMono to
                    listOf("IBMPlexMono-Light", "IBMPlexMono-Regular", "IBMPlexMono-Medium", "IBMPlexMono-Medium", "IBMPlexMono-Medium"),
                ClearlistFonts.figtree to
                    listOf(
                        "Figtree-Regular",
                        "Figtree-Regular",
                        "Figtree-Medium",
                        "Figtree-SemiBold",
                        "Figtree-Bold",
                    ),
                ClearlistFonts.dmSans to listOf("DMSans-Regular", "DMSans-Regular", "DMSans-Medium", "DMSans-SemiBold", "DMSans-Bold"),
                ClearlistFonts.manrope to
                    listOf(
                        "Manrope-Regular",
                        "Manrope-Regular",
                        "Manrope-Medium",
                        "Manrope-SemiBold",
                        "Manrope-Bold",
                    ),
                ClearlistFonts.jetBrainsMono to
                    listOf(
                        "JetBrainsMono-Regular",
                        "JetBrainsMono-Regular",
                        "JetBrainsMono-Medium",
                        "JetBrainsMono-Medium",
                        "JetBrainsMono-Medium",
                    ),
            )
        for ((family, names) in expected) {
            // SwiftUI: ultraLight, thin, light → light; regular; medium; semibold; bold, heavy, black → bold.
            val byWeight = weights.map { family.face(it).postScriptName }
            assertEquals(listOf(names[0], names[0], names[0], names[1], names[2], names[3], names[4], names[4], names[4]), byWeight)
        }
        // The Swift source names the same files.
        val swift = iosSource("Clearlist/UtilitiesStyleTokens.swift").readText()
        val swiftNames = Regex("""(light|regular|medium|semibold|bold): "([\w-]+)"""").findAll(swift).map { it.groupValues[2] }.toSet()
        assertEquals(swiftNames, expected.values.flatten().toSet())
    }

    /** Port of StyleTests `ledgerSetsTypeAStepLighter`. */
    @Test
    fun `ledger sets type a step lighter`() {
        assertEquals(FontWeight.Medium, AppFont.adjusted(ClearlistStyle.LEDGER, FontWeight.SemiBold))
        assertEquals(FontWeight.SemiBold, AppFont.adjusted(ClearlistStyle.LEDGER, FontWeight.Bold))
        assertEquals(FontWeight.SemiBold, AppFont.adjusted(ClearlistStyle.LEDGER, FontWeight.Black))
        assertEquals(FontWeight.Normal, AppFont.adjusted(ClearlistStyle.LEDGER, FontWeight.Normal))
        assertEquals(FontWeight.Bold, AppFont.adjusted(ClearlistStyle.SOFT, FontWeight.Bold))
        assertTrue(AppFont.size(ClearlistStyle.COMPACT, AppTextStyle.BODY) < AppFont.size(ClearlistStyle.NATIVE, AppTextStyle.BODY))
    }

    /** Port of StyleTests `everyBundledFaceLoads`. */
    @Test
    fun `every bundled face loads`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (family in ClearlistFonts.all) {
            for (weight in weights) {
                val face = family.face(weight)
                assertNotNull("${face.postScriptName} isn't in the resources", ResourcesCompat.getFont(context, face.resource))
            }
        }
    }

    @Test
    fun `each style's typefaces`() {
        val sans = ClearlistStyle.entries.associateWith { AppFont.sans(it)?.regular?.postScriptName }
        val mono = ClearlistStyle.entries.associateWith { AppFont.mono(it)?.regular?.postScriptName }
        assertEquals(
            mapOf(
                ClearlistStyle.NATIVE to null,
                ClearlistStyle.LEDGER to "IBMPlexSans-Regular",
                ClearlistStyle.TINT to "Figtree-Regular",
                ClearlistStyle.SOFT to "DMSans-Regular",
                ClearlistStyle.COMPACT to "Manrope-Regular",
            ),
            sans,
        )
        assertEquals(
            mapOf(
                ClearlistStyle.NATIVE to null,
                ClearlistStyle.LEDGER to "IBMPlexMono-Regular",
                ClearlistStyle.TINT to null,
                ClearlistStyle.SOFT to null,
                ClearlistStyle.COMPACT to "JetBrainsMono-Regular",
            ),
            mono,
        )
    }

    @Test
    fun `text style sizes`() {
        val regular = listOf(34f, 28f, 22f, 20f, 17f, 17f, 16f, 15f, 13f, 12f, 11f)
        val compact = listOf(26f, 22f, 20f, 18f, 15f, 15f, 14f, 13f, 12f, 11f, 11f)
        for (style in ClearlistStyle.entries) {
            val expected = if (style == ClearlistStyle.COMPACT) compact else regular
            assertEquals(style.raw, expected, AppTextStyle.entries.map { AppFont.size(style, it) })
        }
    }

    @Test
    fun `app picks the style's face for the weight, at the style's size`() {
        val ledgerHeadline = AppFont.app(ClearlistStyle.LEDGER, AppTextStyle.HEADLINE)
        // Headline is semibold, which Ledger sets as medium.
        assertEquals(ClearlistFonts.plexSans.medium.fontFamily, ledgerHeadline.fontFamily)
        assertEquals(FontWeight.Medium, ledgerHeadline.fontWeight)
        assertEquals(17.sp, ledgerHeadline.fontSize)
        assertEquals(FontSynthesis.None, ledgerHeadline.fontSynthesis)

        val compactBody = AppFont.app(ClearlistStyle.COMPACT, AppTextStyle.BODY)
        assertEquals(ClearlistFonts.manrope.regular.fontFamily, compactBody.fontFamily)
        assertEquals(15.sp, compactBody.fontSize)

        // A face that doesn't exist is never faked: Plex Sans bold is its SemiBold file at its own weight.
        val plexBold = AppFont.app(ClearlistStyle.LEDGER, 30f, FontWeight.Bold)
        assertEquals(ClearlistFonts.plexSans.semibold.fontFamily, plexBold.fontFamily)
        assertEquals(FontWeight.SemiBold, plexBold.fontWeight)
    }

    @Test
    fun `monospaced design uses the style's mono, unadjusted, where it has one`() {
        // Ledger's mono isn't set lighter (iOS adjusts only the sans).
        val ledgerMono = AppFont.app(ClearlistStyle.LEDGER, 12f, FontWeight.SemiBold, FontDesign.MONOSPACED)
        assertEquals(ClearlistFonts.plexMono.medium.fontFamily, ledgerMono.fontFamily)
        // Tint has none: its sans.
        assertEquals(
            ClearlistFonts.figtree.regular.fontFamily,
            AppFont.app(ClearlistStyle.TINT, 12f, FontWeight.Normal, FontDesign.MONOSPACED).fontFamily,
        )
        // Native: the system monospace; rounded has no Android system face, so it is the default sans.
        assertEquals(FontFamily.Monospace, AppFont.app(ClearlistStyle.NATIVE, 12f, design = FontDesign.MONOSPACED).fontFamily)
        assertEquals(FontFamily.Default, AppFont.app(ClearlistStyle.NATIVE, 12f, design = FontDesign.ROUNDED).fontFamily)
    }

    @Test
    fun `numbers are the mono in ledger and compact, else tabular digits`() {
        val ledger = AppFont.appNumber(ClearlistStyle.LEDGER, 72f, FontWeight.Light)
        assertEquals(ClearlistFonts.plexMono.light.fontFamily, ledger.fontFamily)
        assertNull(ledger.fontFeatureSettings)
        val compact = AppFont.appNumber(ClearlistStyle.COMPACT, 12f, FontWeight.Medium)
        assertEquals(ClearlistFonts.jetBrainsMono.medium.fontFamily, compact.fontFamily)

        val soft = AppFont.appNumber(ClearlistStyle.SOFT, 14f)
        assertEquals(ClearlistFonts.dmSans.regular.fontFamily, soft.fontFamily)
        assertEquals("tnum", soft.fontFeatureSettings)
        val native = AppFont.appNumber(ClearlistStyle.NATIVE, 17f, FontWeight.SemiBold)
        assertEquals(FontFamily.Default, native.fontFamily)
        assertEquals(FontWeight.SemiBold, native.fontWeight)
        assertEquals("tnum", native.fontFeatureSettings)
    }
}

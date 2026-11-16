package com.mwbm.clearlist.core.designsystem.type

import androidx.annotation.FontRes
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.mwbm.clearlist.core.designsystem.R

/** One bundled font file: its PostScript name (as iOS names it), resource and real weight. */
public class FontFace internal constructor(
    public val postScriptName: String,
    @param:FontRes public val resource: Int,
    public val weight: FontWeight,
) {
    /** This face alone, so asking for it can never pick another file or fake a weight. */
    public val fontFamily: FontFamily = FontFamily(Font(resource, weight))

    override fun toString(): String = postScriptName
}

/**
 * One typeface's faces by weight (iOS `FontFamily`, UtilitiesStyle.swift:102-133). Families without a light or
 * bold file reuse a neighbour, exactly as iOS does: Plex Sans sets bold in SemiBold, the monospaces stop at
 * Medium, and Figtree, DM Sans and Manrope have no Light.
 */
public class ClearlistFontFamily internal constructor(
    public val light: FontFace,
    public val regular: FontFace,
    public val medium: FontFace,
    public val semibold: FontFace,
    public val bold: FontFace,
) {
    /** The face iOS uses for [weight] (UtilitiesStyle.swift:110-118). */
    public fun face(weight: FontWeight): FontFace =
        when (WeightClass.of(weight)) {
            WeightClass.LIGHT -> light
            WeightClass.REGULAR -> regular
            WeightClass.MEDIUM -> medium
            WeightClass.SEMIBOLD -> semibold
            WeightClass.BOLD -> bold
        }

    /** Every face, for stock (Material) text that asks for a weight by number. */
    public val fontFamily: FontFamily by lazy {
        FontFamily(listOf(light, regular, medium, semibold, bold).distinctBy { it.resource }.map { Font(it.resource, it.weight) })
    }
}

/**
 * The weights SwiftUI names, as [ClearlistFontFamily] sorts them: ultraLight, thin and light → light; heavy and
 * black → bold. Compose weights between SwiftUI's fall into the class below them.
 */
internal enum class WeightClass {
    LIGHT,
    REGULAR,
    MEDIUM,
    SEMIBOLD,
    BOLD,
    ;

    companion object {
        fun of(weight: FontWeight): WeightClass =
            when {
                weight.weight < 400 -> LIGHT
                weight.weight < 500 -> REGULAR
                weight.weight < 600 -> MEDIUM
                weight.weight < 700 -> SEMIBOLD
                else -> BOLD
            }
    }
}

/** The six bundled typefaces (ios/Clearlist/Fonts, all SIL OFL 1.1; licences in assets/licenses/fonts). */
public object ClearlistFonts {
    private fun face(
        name: String,
        resource: Int,
        weight: FontWeight,
    ) = FontFace(name, resource, weight)

    private val plexSansLight = face("IBMPlexSans-Light", R.font.ibm_plex_sans_light, FontWeight.Light)
    private val plexSansRegular = face("IBMPlexSans-Regular", R.font.ibm_plex_sans_regular, FontWeight.Normal)
    private val plexSansMedium = face("IBMPlexSans-Medium", R.font.ibm_plex_sans_medium, FontWeight.Medium)
    private val plexSansSemiBold = face("IBMPlexSans-SemiBold", R.font.ibm_plex_sans_semibold, FontWeight.SemiBold)
    private val plexMonoLight = face("IBMPlexMono-Light", R.font.ibm_plex_mono_light, FontWeight.Light)
    private val plexMonoRegular = face("IBMPlexMono-Regular", R.font.ibm_plex_mono_regular, FontWeight.Normal)
    private val plexMonoMedium = face("IBMPlexMono-Medium", R.font.ibm_plex_mono_medium, FontWeight.Medium)
    private val figtreeRegular = face("Figtree-Regular", R.font.figtree_regular, FontWeight.Normal)
    private val figtreeMedium = face("Figtree-Medium", R.font.figtree_medium, FontWeight.Medium)
    private val figtreeSemiBold = face("Figtree-SemiBold", R.font.figtree_semibold, FontWeight.SemiBold)
    private val figtreeBold = face("Figtree-Bold", R.font.figtree_bold, FontWeight.Bold)
    private val dmSansRegular = face("DMSans-Regular", R.font.dm_sans_regular, FontWeight.Normal)
    private val dmSansMedium = face("DMSans-Medium", R.font.dm_sans_medium, FontWeight.Medium)
    private val dmSansSemiBold = face("DMSans-SemiBold", R.font.dm_sans_semibold, FontWeight.SemiBold)
    private val dmSansBold = face("DMSans-Bold", R.font.dm_sans_bold, FontWeight.Bold)
    private val manropeRegular = face("Manrope-Regular", R.font.manrope_regular, FontWeight.Normal)
    private val manropeMedium = face("Manrope-Medium", R.font.manrope_medium, FontWeight.Medium)
    private val manropeSemiBold = face("Manrope-SemiBold", R.font.manrope_semibold, FontWeight.SemiBold)
    private val manropeBold = face("Manrope-Bold", R.font.manrope_bold, FontWeight.Bold)
    private val jetBrainsMonoRegular = face("JetBrainsMono-Regular", R.font.jetbrains_mono_regular, FontWeight.Normal)
    private val jetBrainsMonoMedium = face("JetBrainsMono-Medium", R.font.jetbrains_mono_medium, FontWeight.Medium)

    // UtilitiesStyle.swift:120-132
    public val plexSans: ClearlistFontFamily =
        ClearlistFontFamily(plexSansLight, plexSansRegular, plexSansMedium, plexSansSemiBold, plexSansSemiBold)
    public val plexMono: ClearlistFontFamily =
        ClearlistFontFamily(plexMonoLight, plexMonoRegular, plexMonoMedium, plexMonoMedium, plexMonoMedium)
    public val figtree: ClearlistFontFamily =
        ClearlistFontFamily(figtreeRegular, figtreeRegular, figtreeMedium, figtreeSemiBold, figtreeBold)
    public val dmSans: ClearlistFontFamily =
        ClearlistFontFamily(dmSansRegular, dmSansRegular, dmSansMedium, dmSansSemiBold, dmSansBold)
    public val manrope: ClearlistFontFamily =
        ClearlistFontFamily(manropeRegular, manropeRegular, manropeMedium, manropeSemiBold, manropeBold)
    public val jetBrainsMono: ClearlistFontFamily =
        ClearlistFontFamily(
            jetBrainsMonoRegular,
            jetBrainsMonoRegular,
            jetBrainsMonoMedium,
            jetBrainsMonoMedium,
            jetBrainsMonoMedium,
        )

    public val all: List<ClearlistFontFamily> = listOf(plexSans, plexMono, figtree, dmSans, manrope, jetBrainsMono)
}

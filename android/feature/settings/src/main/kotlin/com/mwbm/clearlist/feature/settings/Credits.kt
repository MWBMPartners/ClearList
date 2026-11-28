package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.OpenSourceNotices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

// About ▸ Credits (iOS `creditsView`, ViewsSettingsView.swift:909-938) and the licences Android shows with it.

/** Reads a bundled text from the app's assets by its path (`licenses/…`); null when it isn't there. */
internal fun interface CreditsAssets {
    fun read(path: String): String?
}

/** The assets the Credits pages read: the app's own unless a test gives others. */
internal val LocalCreditsAssets = staticCompositionLocalOf<CreditsAssets?> { null }

@Composable
private fun creditsAssets(): CreditsAssets {
    LocalCreditsAssets.current?.let { return it }
    val context = LocalContext.current
    return remember(context) { CreditsAssets { path -> context.readAsset(path) } }
}

private fun Context.readAsset(path: String): String? =
    try {
        assets.open(path).use { it.readBytes().decodeToString() }
    } catch (_: IOException) {
        null
    }

/** What a licence page shows: a typeface's, Material Symbols', or a library's (by its coordinates). */
@Immutable
internal sealed class CreditsLicense {
    abstract val key: String

    data class Bundled(
        val title: String,
        val path: String,
    ) : CreditsLicense() {
        override val key: String get() = "bundled:$path"
    }

    data class Library(
        val coordinates: String,
    ) : CreditsLicense() {
        override val key: String get() = "library:$coordinates"
    }

    companion object {
        /** The licence a page key names (saved across a configuration change). */
        fun of(key: String): CreditsLicense? =
            when {
                key.startsWith("library:") -> Library(key.removePrefix("library:"))
                key.startsWith("bundled:") -> BUNDLED.firstOrNull { it.path == key.removePrefix("bundled:") }
                else -> null
            }

        /** The six typefaces (all SIL OFL 1.1, the same files iOS bundles) and Material Symbols (Apache 2.0). */
        val TYPEFACES: List<Bundled> =
            listOf(
                Bundled("IBM Plex Sans", "licenses/fonts/OFL-IBMPlexSans.txt"),
                Bundled("IBM Plex Mono", "licenses/fonts/OFL-IBMPlexMono.txt"),
                Bundled("Figtree", "licenses/fonts/OFL-Figtree.txt"),
                Bundled("DM Sans", "licenses/fonts/OFL-DMSans.txt"),
                Bundled("Manrope", "licenses/fonts/OFL-Manrope.txt"),
                Bundled("JetBrains Mono", "licenses/fonts/OFL-JetBrainsMono.txt"),
            )
        val MATERIAL_SYMBOLS: Bundled = Bundled("Material Symbols", "licenses/material-symbols/LICENSE.txt")
        val BUNDLED: List<Bundled> = TYPEFACES + MATERIAL_SYMBOLS
    }
}

/** The libraries the app ships, from the report the build bundles ([OpenSourceNotices]); empty until read. */
@Composable
internal fun rememberLibraries(): List<OpenSourceNotices.Library> {
    val assets = creditsAssets()
    val libraries by produceState(emptyList<OpenSourceNotices.Library>(), assets) {
        value =
            withContext(Dispatchers.IO) {
                assets.read(OpenSourceNotices.LIBRARIES_PATH)?.let { runCatching { OpenSourceNotices.parse(it) }.getOrNull() }.orEmpty()
            }
    }
    return libraries
}

/**
 * Credits, pushed from About: iOS's two sections in Android's words where iOS names Apple's frameworks (Compose and
 * Room for SwiftUI and SwiftData, Material Symbols for SF Symbols, ML Kit for Vision, Android's speech recognition for
 * Apple's Speech framework, the ongoing shopping notification's Live Updates for ActivityKit's Live Activities), the
 * typefaces word for word, then Android's Licenses: each typeface's SIL Open Font License, Material Symbols' Apache
 * License, and every open-source library.
 */
@Composable
internal fun CreditsPage(
    onBack: () -> Unit,
    onOpen: (CreditsLicense) -> Unit,
    onLibraries: () -> Unit,
) {
    val title = stringResource(R.string.credits_title)
    val text = ClearlistTheme.colors.text
    val line: (Int) -> @Composable (RowPosition) -> Unit = { id ->
        { position -> FormRow(position) { BasicText(stringResource(id), style = formBody(text)) } }
    }
    val licence: (CreditsLicense.Bundled) -> @Composable (RowPosition) -> Unit = { bundled ->
        { position -> ActionRow(position, bundled.title, { onOpen(bundled) }, chevron = true) }
    }
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(PAGE_TOP))
            FormSections(
                listOf(
                    FormSection(
                        null,
                        listOf(
                            line(R.string.credits_built_with),
                            line(R.string.credits_icons),
                            line(R.string.credits_ocr),
                            line(R.string.credits_voice),
                            line(R.string.credits_live_updates),
                            line(R.string.credits_weather),
                            { position ->
                                FormRow(position, Modifier.testTag("credits-timezone")) {
                                    BasicText(stringResource(R.string.credits_timezone), style = formBody(text))
                                }
                            },
                        ),
                    ),
                    FormSection(
                        stringResource(R.string.credits_typefaces),
                        listOf(
                            line(R.string.credits_plex),
                            line(R.string.credits_figtree),
                            line(R.string.credits_dm_sans),
                            line(R.string.credits_manrope),
                            { position ->
                                FormRow(position) { BasicText(stringResource(R.string.credits_ofl), style = formBody(formSecondaryText())) }
                            },
                        ),
                    ),
                    FormSection(
                        stringResource(R.string.credits_licenses),
                        CreditsLicense.BUNDLED.map(licence) +
                            listOf { position ->
                                ActionRow(position, stringResource(R.string.credits_libraries), onLibraries, chevron = true)
                            },
                    ),
                    // The Day map's credit (M9a): below the licences, where the page's first screen is unchanged.
                    FormSection(
                        null,
                        listOf { position ->
                            FormRow(position, Modifier.testTag("credits-map-data")) {
                                BasicText(stringResource(R.string.credits_map_data), style = formBody(text))
                            }
                        },
                    ),
                ),
            )
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
}

/** A library's row on the libraries page, for tests. */
internal fun libraryTag(coordinates: String): String = "library-$coordinates"

/** Open-Source Libraries: every library the app ships, by name, each with its version and licences. */
@Composable
internal fun LibrariesPage(
    libraries: List<OpenSourceNotices.Library>,
    onBack: () -> Unit,
    onOpen: (CreditsLicense) -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    val title = stringResource(R.string.credits_libraries)
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        LazyColumn(
            Modifier.weight(1f),
            state = listState,
            contentPadding =
                PaddingValues(
                    top = PAGE_TOP + 14.dp,
                    bottom =
                        footInset() + 32.dp,
                ),
        ) {
            itemsIndexed(libraries, key = { _, library -> library.coordinates }) { index, library ->
                val position = RowPosition.of(index, libraries.size)
                FormRow(
                    position,
                    Modifier
                        .testTag(libraryTag(library.coordinates))
                        .clickable(role = Role.Button) { onOpen(CreditsLicense.Library(library.coordinates)) },
                    vertical = LIBRARY_ROW_PADDING,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(library.title, style = formBody(ClearlistTheme.colors.text))
                        BasicText(
                            stringResource(R.string.credits_library_caption, library.version, library.licenseNames),
                            style = textStyle(AppTextStyle.CAPTION, formSecondaryText()),
                        )
                    }
                    Symbol("chevron.right", 17f, formTertiaryLabel())
                }
            }
        }
    }
}

/**
 * A licence's page: a typeface's or Material Symbols' text as bundled, or a library's coordinates and version, each
 * licence it declares (one only named by its terms' address opens in the browser, [onOpenLink]), and its texts: its
 * own notice, then the Apache License 2.0's.
 */
@Composable
internal fun LicensePage(
    license: CreditsLicense,
    libraries: List<OpenSourceNotices.Library>,
    onBack: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val assets = creditsAssets()
    val library = (license as? CreditsLicense.Library)?.let { wanted -> libraries.firstOrNull { it.coordinates == wanted.coordinates } }
    val title =
        when (license) {
            is CreditsLicense.Bundled -> license.title
            is CreditsLicense.Library -> library?.title ?: license.coordinates
        }
    val paths =
        when (license) {
            is CreditsLicense.Bundled -> listOf(license.path)
            is CreditsLicense.Library -> library?.let(OpenSourceNotices::textPaths).orEmpty()
        }
    val texts by produceState(emptyList<String>(), paths, assets) {
        value = withContext(Dispatchers.IO) { paths.mapNotNull { assets.read(it)?.trimEnd() } }
    }
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(PAGE_TOP))
            val sections = mutableListOf<FormSection>()
            if (library != null) {
                val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
                rows += { position ->
                    FormRow(position, Modifier.semantics(mergeDescendants = true) {}) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(library.coordinates, style = formBody(colors.text))
                            BasicText(library.version, style = textStyle(AppTextStyle.CAPTION, formSecondaryText()))
                        }
                    }
                }
                for (declared in library.licenses) {
                    val url = declared.url
                    rows += { position: RowPosition ->
                        if (url != null) {
                            // Its terms' address, opened in the browser: Material's open-in-new glyph, not a push's chevron.
                            FormRow(position, Modifier.clickable(role = Role.Button) { onOpenLink(url) }) {
                                BasicText(declared.name, Modifier.weight(1f), style = formBody(colors.text))
                                Symbol("arrow.up.right.square", 17f, formTertiaryLabel())
                            }
                        } else {
                            FormRow(position) { BasicText(declared.name, style = formBody(colors.text)) }
                        }
                    }
                }
                sections += FormSection(null, rows)
            }
            for (text in texts) {
                sections +=
                    FormSection(
                        null,
                        listOf { position ->
                            FormRow(position, vertical = 16.dp) {
                                BasicText(text, Modifier.fillMaxWidth(), style = textStyle(AppTextStyle.FOOTNOTE, colors.text))
                            }
                        },
                    )
            }
            FormSections(sections)
            Spacer(Modifier.height(footInset() + 32.dp))
        }
    }
}

/** A pushed page's first card, 38 below its bar, as Currency's and iOS's Credits (settings-credits-*). */
private val PAGE_TOP = 24.dp
private val LIBRARY_ROW_PADDING = 10.dp

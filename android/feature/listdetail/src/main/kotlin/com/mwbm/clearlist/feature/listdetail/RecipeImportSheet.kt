package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import kotlinx.coroutines.launch

/** The recipe URL field. */
internal const val RECIPE_URL_TAG: String = "recipe-url"

/** An ingredient's row, by its place in the recipe. */
internal fun recipeIngredientTag(index: Int): String = "recipe-ingredient-$index"

/** What the Import Recipe sheet's controls do. */
internal class RecipeImportActions(
    val typeUrl: (String) -> Unit = {},
    val importRecipe: () -> Unit = {},
    val toggle: (Int) -> Unit = {},
    val toggleAll: () -> Unit = {},
    val add: () -> Unit = {},
)

/**
 * More ▸ Import Recipe over a list (iOS `RecipeImportSheet`, ViewsRecipeImportSheet.swift), on its own [viewModel]:
 * slides away once the ingredients are in (with the success haptic), when the list goes or becomes view-only, or on
 * Cancel, a drag down or Back; [onDismiss] runs once it has gone.
 */
@Composable
public fun RecipeImportSheet(
    viewModel: RecipeImportViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel) {
            RecipeImportActions(viewModel::typeUrl, viewModel::importRecipe, viewModel::toggle, viewModel::toggleAll, viewModel::add)
        }
    RecipeImportSheet(state, actions, onDismiss)
}

/**
 * The sheet for [state], large (iOS's `.sheet` with no detents) on the system background: Cancel and "Import
 * Recipe", then the URL to paste, or once a recipe is read, its ingredients to choose and "Add n Items to {list}".
 */
@Composable
internal fun RecipeImportSheet(
    state: RecipeImportState,
    actions: RecipeImportActions,
    onDismiss: () -> Unit,
) {
    val haptics = rememberClearlistHaptics()
    val title = stringResource(R.string.recipe_title)
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismissed()
        }
    }
    LaunchedEffect(state.added, state.isGone) {
        if (state.added) haptics(ClearlistHaptic.SUCCESS)
        if (state.added || state.isGone) close()
    }
    LocalSheetWindow.current.Show(sheet, onDismiss, false, recipeSheetBackground()) {
        val inPlace = LocalSheetsInPlace.current
        // Clear of the navigation bar, and of the keyboard while it shows.
        val insets =
            if (inPlace != null) {
                Modifier.padding(bottom = inPlace.bottomInset)
            } else {
                Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            }
        Column(Modifier.fillMaxSize().then(insets).semantics { paneTitle = title }) {
            SheetBar(
                title,
                SHEET_BAR_HEIGHT,
                leading = {
                    SheetButton(
                        stringResource(R.string.cancel),
                        appText(17f, primaryLabel(), FontWeight.Normal),
                        onClick = close,
                    )
                },
                trailing = {},
            )
            val recipe = state.form.recipe
            if (recipe == null) UrlInput(state, actions) else RecipePreview(state, recipe, actions)
        }
    }
}

/**
 * The URL to paste (ViewsRecipeImportSheet.swift:153-206): the list's colour on a 56 pt fork and knife, the prompt, the
 * rounded-border field, the reason a fetch failed in red, and "Import Recipe" in the style's accent (a spinner while
 * it fetches), a third of the free space above and two thirds below.
 */
@Composable
private fun UrlInput(
    state: RecipeImportState,
    actions: RecipeImportActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val form = state.form
    val accent = state.list?.let { listAccent(it) } ?: colors.accent
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(GAP))
        Symbol("fork.knife.circle", 56f, accent, scales = false)
        Spacer(Modifier.height(GAP))
        BasicText(
            stringResource(R.string.recipe_prompt),
            Modifier.padding(horizontal = 24.dp),
            style = appText(16f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(GAP))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UrlField(form.urlText, actions.typeUrl)
            form.errorMessage?.let { message ->
                BasicText(message, Modifier.padding(horizontal = 24.dp), style = appText(13f, WarningText.color()))
            }
            Box(Modifier.padding(horizontal = 24.dp)) {
                if (form.isLoading) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                        val importing = stringResource(R.string.recipe_importing)
                        CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = importing },
                            color = colors.textSecondary,
                            strokeWidth = 2.dp,
                        )
                    }
                } else {
                    // Greyed while the field is empty, as iOS's accent button reads `isEnabled` (audit L3).
                    AccentButton(
                        stringResource(R.string.recipe_import),
                        onClick = { actions.importRecipe() },
                        color = tokens.brand,
                        enabled = form.canImport,
                    )
                }
            }
        }
        Spacer(Modifier.height(GAP))
        Spacer(Modifier.weight(2f))
        Spacer(Modifier.height(GAP))
    }
}

/**
 * SwiftUI's `.roundedBorder` field: 34 tall, the system background with a faint rim and 5 corners; no capitals or
 * corrections, a URL keyboard. The placeholder's address shows as a link, as SwiftUI reads it as Markdown.
 */
@Composable
private fun UrlField(
    text: String,
    onTextChange: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val dark = tokens.darkMode
    val placeholder = stringResource(R.string.recipe_url_placeholder)
    // The placeholder is an example, so the field is named for a screen reader (iOS `TextField("Recipe link", prompt:)`).
    val label = stringResource(R.string.recipe_link_label)
    val link = tokens.system.blue
    val placeholderColor = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val hint =
        remember(placeholder, link, placeholderColor) {
            val address = placeholder.trimEnd('.')
            buildAnnotatedString {
                withStyle(SpanStyle(color = link)) { append(address) }
                withStyle(SpanStyle(color = placeholderColor)) { append(placeholder.drop(address.length)) }
            }
        }
    val shape = RoundedCornerShape(5.dp)
    BasicTextField(
        value = text,
        onValueChange = onTextChange,
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .testTag(RECIPE_URL_TAG)
                .semantics { contentDescription = label },
        singleLine = true,
        textStyle = appText(17f, primaryLabel()),
        cursorBrush = SolidColor(tokens.system.blue),
        keyboardOptions =
            KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .background(if (dark) Color.Black else Color.White, shape)
                    .border(0.5.dp, if (dark) Color(0xFF2C2C2E) else Color(0xFFDDDDDF), shape)
                    .padding(horizontal = 7.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) BasicText(hint, style = appText(17f, placeholderColor), maxLines = 1)
                field()
            }
        },
    )
}

/**
 * A recipe read (ViewsRecipeImportSheet.swift:208-321): its name, servings, prep and cook times, "n of m selected"
 * with Select All or Deselect All, each ingredient a row with its circle (ticked in the list's colour) 16 apart with
 * dividers inset 52; then, on the style's surface, "Add n Items to {list}" in the accent, grey with nothing chosen.
 */
@Composable
private fun RecipePreview(
    state: RecipeImportState,
    recipe: ParsedRecipe,
    actions: RecipeImportActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val form = state.form
    val accent = state.list?.let { listAccent(it) } ?: colors.accent
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(recipe.name, style = appText(22f, primaryLabel(), FontWeight.Bold))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    recipe.servings?.let { RecipeLabel("person.2", it) }
                    recipe.prepTime?.let { RecipeLabel("clock", stringResource(R.string.recipe_prep, it)) }
                    recipe.cookTime?.let { RecipeLabel("flame", stringResource(R.string.recipe_cook, it)) }
                }
            }
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    stringResource(R.string.recipe_selected, form.selectedCount, form.ingredientCount),
                    Modifier.weight(1f),
                    style = appText(14f, colors.textSecondary),
                )
                BasicText(
                    stringResource(if (form.allSelected) R.string.recipe_deselect_all else R.string.recipe_select_all),
                    // 48 dp tall to hit (iOS 44 pt, FL2-L6); the words stay as small as they were.
                    Modifier.heightIn(min = MinTouch).clickable(role = Role.Button, onClick = actions.toggleAll).wrapContentHeight(),
                    style = appText(14f, primaryLabel(), FontWeight.Medium),
                )
            }
            recipe.ingredients.forEachIndexed { index, ingredient ->
                val chosen = index in form.included
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(chosen, role = Role.Checkbox) { actions.toggle(index) }
                        .testTag(recipeIngredientTag(index))
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol(if (chosen) "checkmark.circle.fill" else "circle", 17f, if (chosen) accent else tokens.system.gray4)
                    BasicText(ingredient, Modifier.weight(1f), style = appText(15f, primaryLabel()))
                }
                if (index < recipe.ingredients.lastIndex) Hairline(Modifier.padding(start = 52.dp))
            }
        }
        Column(Modifier.fillMaxWidth().background(colors.surface)) {
            Hairline()
            AccentButton(
                pluralStringResource(R.plurals.recipe_add, form.selectedCount, form.selectedCount, state.list?.name.orEmpty()),
                onClick = actions.add,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
                color = tokens.brand,
                enabled = form.canAdd,
            )
        }
    }
}

/** SwiftUI's `Label(text, systemImage:)` at 13 pt in the secondary colour. */
@Composable
private fun RecipeLabel(
    symbol: String,
    text: String,
) {
    val secondary = ClearlistTheme.colors.textSecondary
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol(symbol, 13f, secondary)
        BasicText(AnnotatedString(text), style = appText(13f, secondary))
    }
}

/** SwiftUI's `Divider`: a hairline in UIKit's separator colour. */
@Composable
private fun Hairline(modifier: Modifier = Modifier) {
    val color = if (ClearlistTheme.tokens.darkMode) Color(0x99545458) else Color(0x4A3C3C43)
    Box(modifier.fillMaxWidth().height(Dp.Hairline).background(color))
}

/** UIKit's `label` (SwiftUI `.primary` on a sheet): black, or white in dark mode. */
@Composable
@ReadOnlyComposable
private fun primaryLabel(): Color = if (ClearlistTheme.tokens.darkMode) Color.White else Color.Black

/** UIKit's (elevated) `systemBackground`, which a sheet's navigation stack fills in every style (docs/ios-reference/components/recipe-*). */
@Composable
@ReadOnlyComposable
private fun recipeSheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

/** The space iOS's `VStack(spacing: 24)` leaves between the URL view's parts. */
private val GAP = 24.dp

package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTick
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.component.sheetBottomInset
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import com.mwbm.clearlist.core.featureslogic.RecipeImportForm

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
 * The sheet for [state], large (iOS's `.sheet` with no detents): Cancel and "Import Recipe", then a page with the URL
 * to paste, or once a recipe is read, its ingredients to choose, and what does it at the foot.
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
    val close = rememberSheetClose(sheet::hide, onDismiss)
    LaunchedEffect(state.added, state.isGone) {
        if (state.added) haptics(ClearlistHaptic.SUCCESS)
        if (state.added || state.isGone) close()
    }
    LocalSheetWindow.current.Show(sheet, onDismiss, false, ClearlistTheme.colors.canvas) {
        CompositionLocalProvider(LocalPageHex provides state.list?.accentColorHex) {
            val recipe = state.form.recipe
            PageScreen(
                // Clear of the navigation bar, and of the keyboard while it shows.
                Modifier.sheetBottomInset(ime = true).semantics { paneTitle = title },
                bar = {
                    SheetBar(
                        title,
                        SHEET_BAR_HEIGHT,
                        leading = {
                            SheetButton(
                                stringResource(R.string.cancel),
                                appText(17f, ClearlistTheme.colors.text, FontWeight.Normal),
                                onClick = close,
                            )
                        },
                        trailing = {},
                    )
                },
                foot = { if (recipe == null) ImportButton(state.form, actions) else AddButton(state, actions) },
            ) {
                if (recipe == null) UrlInput(state, actions) else RecipePreview(state.form, recipe, actions)
            }
        }
    }
}

/** The URL to paste, what it is for, and the reason a fetch failed. */
@Composable
private fun UrlInput(
    state: RecipeImportState,
    actions: RecipeImportActions,
) {
    val label = stringResource(R.string.recipe_link_label)
    PageSection(label, note = stringResource(R.string.recipe_note, state.list?.name.orEmpty())) {
        RecipeInput(
            state.form.urlText,
            actions.typeUrl,
            label,
            RECIPE_URL_TAG,
            Modifier.fillMaxWidth(),
            placeholder = stringResource(R.string.recipe_url_placeholder),
            keyboard = KeyboardType.Uri,
        )
    }
    state.form.errorMessage?.let { PageNote(it, warning = true) }
}

@Composable
private fun ImportButton(
    form: RecipeImportForm,
    actions: RecipeImportActions,
) {
    if (form.isLoading) {
        Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.Center) {
            val importing = stringResource(R.string.recipe_importing)
            CircularProgressIndicator(
                Modifier.size(20.dp).semantics { contentDescription = importing },
                color = ClearlistTheme.colors.textSecondary,
                strokeWidth = 2.dp,
            )
        }
    } else {
        PageButton(stringResource(R.string.recipe_import), actions.importRecipe, primary = true, enabled = form.canImport)
    }
}

/** A recipe read: its name, servings, prep and cook times, and its ingredients, each to take or leave. */
@Composable
private fun RecipePreview(
    form: RecipeImportForm,
    recipe: ParsedRecipe,
    actions: RecipeImportActions,
) {
    val facts =
        listOfNotNull(
            recipe.servings?.let { stringResource(R.string.recipe_serves_text, it) },
            recipe.prepTime?.let { stringResource(R.string.recipe_prep, it) },
            recipe.cookTime?.let { stringResource(R.string.recipe_cook, it) },
        )
    PageTitle(recipe.name, detail = facts.joinToString(" · ").ifEmpty { null })
    PageSection(
        stringResource(R.string.recipe_ingredients),
        trailing = {
            BasicText(
                stringResource(if (form.allSelected) R.string.recipe_deselect_all else R.string.recipe_select_all),
                // 48 dp tall to hit (iOS 44 pt, FL2-L6); the words stay as small as they were.
                Modifier.heightIn(min = MinTouch).clickable(role = Role.Button, onClick = actions.toggleAll).wrapContentHeight(),
                style = appText(14f, ClearlistTheme.colors.text, FontWeight.Medium),
            )
        },
    ) {
        recipe.ingredients.forEachIndexed { index, ingredient ->
            val chosen = index in form.included
            PageRow(
                ingredient,
                Modifier.toggleable(chosen, role = Role.Checkbox) { actions.toggle(index) }.testTag(recipeIngredientTag(index)),
                prose = true,
                leading = { PageTick(chosen) },
            )
        }
    }
}

@Composable
private fun AddButton(
    state: RecipeImportState,
    actions: RecipeImportActions,
) {
    val form = state.form
    PageButton(
        pluralStringResource(R.plurals.recipe_add, form.selectedCount, form.selectedCount, state.list?.name.orEmpty()),
        actions.add,
        primary = true,
        enabled = form.canAdd,
    )
}

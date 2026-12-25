package com.mwbm.clearlist.feature.cooking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ColorMarker
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageRows
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.model.Recipe

/**
 * Cooking, over the whole app (iOS `CookingEntry`): what is already being cooked, else the project's running session,
 * the person's recipes, or the plan reviewed before starting.
 */
@Composable
public fun CookingHost(
    viewModel: CookingViewModel,
    request: CookingRequest,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(request.id) { viewModel.open(request) }
    val cooking by viewModel.cooking.collectAsStateWithLifecycle()
    val close = {
        viewModel.dismissNotice()
        onClose()
    }
    BackHandler(onBack = close)
    val entry = viewModel.entry
    Box(
        modifier
            .fillMaxSize()
            .background(ClearlistTheme.colors.canvas)
            // Nothing under this screen is touched through it.
            .pointerInput(Unit) {},
    ) {
        if (entry.requestId != request.id) return@Box
        val state = cooking.state
        val notice = cooking.notice
        when {
            state != null -> {
                // Something else is already cooking than what was asked for.
                val another =
                    entry.asked.isNotEmpty() &&
                        state.payload.dishes.map { it.title } !=
                        entry.asked.take(CookPayload.MAX_DISHES).map { it.document.title }
                CookingSession(
                    viewModel,
                    state,
                    cooking.isOffline,
                    notice,
                    another,
                    close,
                    onEnded = { if (another) viewModel.again() else close() },
                    onSetTime = if (another || entry.asked.isEmpty()) null else viewModel::planForTime,
                )
            }
            notice != null -> CookingStopped(cookingWords().notice(notice), close)
            entry.isJoining -> CookingLoading(close)
            entry.dishes.isEmpty() -> {
                val recipes by viewModel.recipes.collectAsStateWithLifecycle()
                CookingChooser(recipes, viewModel::choose, close)
            }
            entry.needsPlan -> CookingReview(viewModel, close)
        }
    }
}

/** The title between Close and what the screen offers. */
@Composable
internal fun CookingTopBar(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.testTag("cooking-close").heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClose),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicText(stringResource(R.string.cooking_close), style = appText(17f, ClearlistTheme.colors.accent))
        }
        BasicText(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

@Composable
internal fun CookingStopped(
    message: String,
    onClose: () -> Unit,
) {
    PageScreen(
        Modifier.testTag("cooking-stopped"),
        bar = { CookingTopBar(stringResource(R.string.cooking_title), onClose) },
        foot = { PageButton(stringResource(R.string.cooking_close), onClose, primary = true) },
    ) {
        PageTitle(stringResource(R.string.cooking_stopped_title), detail = message)
    }
}

@Composable
private fun CookingLoading(onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        CookingTopBar(stringResource(R.string.cooking_title), onClose)
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            CircularProgressIndicator(color = ClearlistTheme.colors.accent)
            BasicText(
                stringResource(R.string.cooking_looking),
                style = appText(15f, ClearlistTheme.colors.textSecondary),
            )
        }
    }
}

/** The person's recipes (iOS `CookingChooser`); [recipes] null while they are read. */
@Composable
internal fun CookingChooser(
    recipes: List<Recipe>?,
    onChoose: (Recipe) -> Unit,
    onClose: () -> Unit,
) {
    val ledger = ClearlistTheme.style == ClearlistStyle.LEDGER
    PageScreen(bar = { CookingTopBar(stringResource(R.string.cooking_start), onClose) }) {
        if (recipes == null) return@PageScreen
        if (recipes.isEmpty()) {
            PageTitle(
                stringResource(R.string.cooking_no_recipes),
                detail = stringResource(R.string.cooking_no_recipes_body),
            )
            return@PageScreen
        }
        PageTitle(stringResource(R.string.cooking_choose))
        PageRows(recipes, hex = { RecipeHue.hex(it.name) }) { recipe ->
            PageRow(
                recipe.name,
                Modifier
                    .testTag("cooking-choose-${recipe.name}")
                    .clickable(role = Role.Button) { onChoose(recipe) },
                leading = if (ledger) null else ({ ColorMarker(RecipeHue.hex(recipe.name), "fork.knife", size = 34.dp) }),
                trailing = { PageChevron() },
            )
        }
    }
}

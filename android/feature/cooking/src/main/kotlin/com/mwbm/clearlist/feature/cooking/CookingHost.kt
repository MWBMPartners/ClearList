package com.mwbm.clearlist.feature.cooking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookingRequest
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
                CookingSession(viewModel, state, cooking.isOffline, notice, another, close)
            }
            notice != null -> CookingStopped(cookingWords().notice(notice), close)
            entry.isJoining -> CookingLoading(close)
            entry.dishes.isEmpty() -> {
                val recipes by viewModel.recipes.collectAsStateWithLifecycle()
                CookingChooser(recipes, viewModel::choose, close)
            }
            else -> CookingReview(viewModel, close)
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
        CookingTextButton(stringResource(R.string.cooking_close), onClose, Modifier.testTag("cooking-close"))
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

/** A title, a message and Close, in the middle of the screen. */
@Composable
internal fun CookingMessage(
    title: String,
    message: String,
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        CookingText(title, 20f, Modifier.semantics { heading() }, weight = FontWeight.SemiBold)
        CookingText(message, 15f, secondary = true)
    }
}

@Composable
internal fun CookingStopped(
    message: String,
    onClose: () -> Unit,
) {
    Column(Modifier.fillMaxSize().testTag("cooking-stopped")) {
        CookingTopBar(stringResource(R.string.cooking_title), onClose)
        CookingMessage(stringResource(R.string.cooking_stopped_title), message)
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
            CookingText(stringResource(R.string.cooking_looking), 15f, secondary = true)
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
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        CookingTopBar(stringResource(R.string.cooking_start), onClose)
        if (recipes == null) return@Column
        if (recipes.isEmpty()) {
            CookingMessage(stringResource(R.string.cooking_no_recipes), stringResource(R.string.cooking_no_recipes_body))
            return@Column
        }
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            item { StyleSectionTitle(stringResource(R.string.cooking_choose), Modifier.padding(vertical = 8.dp)) }
            items(recipes, key = { it.id.toString() }) { recipe ->
                Box(Modifier.padding(bottom = 8.dp)) {
                    CookingTextButton(
                        recipe.name,
                        { onChoose(recipe) },
                        Modifier
                            .fillMaxWidth()
                            .styledCard()
                            .padding(horizontal = 16.dp)
                            .testTag("cooking-choose-${recipe.name}"),
                    )
                }
            }
        }
    }
}

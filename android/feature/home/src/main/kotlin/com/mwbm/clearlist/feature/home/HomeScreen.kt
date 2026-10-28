package com.mwbm.clearlist.feature.home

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.HomeContent
import com.mwbm.clearlist.core.featureslogic.ItemMatch
import com.mwbm.clearlist.core.model.ClearList

/** iOS's list row identifier (ViewsHomeView.swift:924, :1004, :1044; inventory §6). */
public fun listTag(name: String): String = "list-$name"

/**
 * The Lists screen, drawn plainly: M7b draws it in the five styles on M6b's components. It shows what Home's data
 * holds (the sections in iOS's order, each list's count of what's left, search, the empty and no-results states)
 * so the data can be seen working. [tabBar] draws the style's tab bar, told whether there are lists (New list
 * shows only then).
 */
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenList: (ClearList) -> Unit,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    HomeScreen(state, onSearch = viewModel::search, onOpenList = onOpenList, tabBar = tabBar, modifier = modifier)
}

@Composable
internal fun HomeScreen(
    state: HomeState,
    onSearch: (String) -> Unit,
    onOpenList: (ClearList) -> Unit,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        Column(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
            BasicText(
                stringResource(R.string.home_title),
                style = AppFont.app(AppTextStyle.LARGE_TITLE, FontWeight.Bold).copy(color = colors.text),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
            )
            SearchField(state.query, onSearch)
            val content = state.content
            when {
                !state.loaded -> Unit
                !content.hasAnyLists -> Message(stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_message))
                state.showsNoResults ->
                    Message(
                        stringResource(R.string.home_no_results_title, state.query),
                        stringResource(R.string.home_no_results_message),
                    )
                else -> Lists(content, showsHeader = state.query.isEmpty(), onOpenList)
            }
        }
        tabBar(state.content.hasAnyLists)
    }
}

@Composable
private fun SearchField(
    query: String,
    onSearch: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text)
    BasicTextField(
        value = query,
        onValueChange = onSearch,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(colors.accent),
        modifier =
            Modifier
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .fillMaxWidth()
                .background(colors.field, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
        decorationBox = { field ->
            Box {
                if (query.isEmpty()) BasicText(stringResource(R.string.home_search_prompt), style = style.copy(color = colors.textTertiary))
                field()
            }
        },
    )
}

@Composable
private fun Message(
    title: String,
    message: String,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxSize().padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(title, style = AppFont.app(AppTextStyle.TITLE2, FontWeight.Bold).copy(color = colors.text, textAlign = TextAlign.Center))
        BasicText(message, style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary, textAlign = TextAlign.Center))
    }
}

@Composable
private fun Lists(
    content: HomeContent,
    showsHeader: Boolean,
    onOpenList: (ClearList) -> Unit,
) {
    val style = ClearlistTheme.style
    val sections = content.sections
    val itemsText = pluralStringResource(R.plurals.home_items, content.openTotals.remaining, content.openTotals.remaining)
    val listsText = pluralStringResource(R.plurals.home_lists, content.openTotals.lists, content.openTotals.lists)
    val summary = stringResource(R.string.home_summary, itemsText, listsText)
    // Titles as iOS shows them (ViewsHomeView.swift:812-877): Native titles Lists only under Pinned lists, Tint neither.
    val pinnedTitle = stringResource(R.string.home_section_pinned).takeIf { style != ClearlistStyle.TINT }
    val listsTitle =
        stringResource(if (style == ClearlistStyle.SOFT) R.string.home_section_all_lists else R.string.home_section_lists)
            .takeIf { style != ClearlistStyle.TINT && (sections.pinned.isNotEmpty() || style != ClearlistStyle.NATIVE) }
    val templatesTitle = stringResource(R.string.home_section_templates)
    val matchesTitle = stringResource(R.string.home_section_item_matches)
    LazyColumn(Modifier.fillMaxSize()) {
        if (showsHeader) item(key = "header") { Detail(summary, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
        listSection("pinned", pinnedTitle, sections.pinned, content, onOpenList)
        listSection("lists", listsTitle, sections.regular, content, onOpenList)
        if (sections.templates.isNotEmpty()) {
            item(key = "templates") { SectionTitle(templatesTitle) }
            items(sections.templates, key = { "template-${it.key}" }) { template ->
                val count = content.stats(template).totalCount
                HomeRow(name = template.name, detail = pluralStringResource(R.plurals.home_items, count, count), onClick = null)
            }
        }
        if (sections.itemMatches.isNotEmpty()) {
            item(key = "matches") { SectionTitle(matchesTitle) }
            items(sections.itemMatches, key = { "match-${it.list.key}" }) { match -> MatchRow(match, onOpenList) }
        }
    }
}

private fun LazyListScope.listSection(
    key: String,
    title: String?,
    lists: List<ClearList>,
    content: HomeContent,
    onOpenList: (ClearList) -> Unit,
) {
    if (lists.isEmpty()) return
    if (title != null) item(key = key) { SectionTitle(title) }
    items(lists, key = { "$key-${it.key}" }) { list ->
        HomeRow(name = list.name, detail = content.stats(list).uncheckedCount.toString(), onClick = { onOpenList(list) })
    }
}

@Composable
private fun SectionTitle(title: String) {
    val colors = ClearlistTheme.colors
    BasicText(
        title,
        style = AppFont.app(AppTextStyle.FOOTNOTE, FontWeight.SemiBold).copy(color = colors.textSecondary),
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
    )
}

@Composable
private fun HomeRow(
    name: String,
    detail: String,
    onClick: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(if (onClick != null) Modifier.testTag(listTag(name)).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            name,
            style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Detail(detail)
    }
}

@Composable
private fun MatchRow(
    match: ItemMatch,
    onOpenList: (ClearList) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(listTag(match.list.name))
            .clickable { onOpenList(match.list) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(match.list.name, style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = colors.textSecondary))
        val names = match.shownItems.joinToString("  ") { it.name } + match.moreText?.let { "  $it" }.orEmpty()
        BasicText(
            names,
            style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.text),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Detail(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(text, style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = ClearlistTheme.colors.textSecondary), modifier = modifier)
}

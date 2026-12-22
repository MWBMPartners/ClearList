package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import kotlinx.coroutines.launch

/**
 * What a shared list would get, part by part, before anything is put there (ARCHITECTURE A12; iOS `SharedPartsSheet`,
 * ViewsItemPlaces.swift). [done] gets the parts left ticked.
 */
@Composable
public fun SharedPartsSheet(
    name: String,
    facts: ItemFacts,
    target: String,
    confirm: String,
    done: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val parts = facts.shareableParts
    var left by remember { mutableStateOf(emptySet<String>()) }
    val locale = LocalConfiguration.current.locales[0]
    val words = detailWords(facts, locale).associateBy { it.part }
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                target,
                60.dp,
                leading = { SheetButton(stringResource(R.string.shared_parts_cancel), appText(17f, colors.accent), onClick = close) },
                trailing = {
                    SheetButton(confirm, appText(17f, colors.accent), onClick = {
                        done(parts.toSet() - left)
                        close()
                    })
                },
            )
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicText(name, style = appText(17f, colors.text))
                BasicText(
                    stringResource(R.string.shared_parts_header, target),
                    Modifier.semantics { heading() },
                    style = appText(13f, colors.textSecondary),
                )
                if (parts.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().styledCard().padding(horizontal = 12.dp)) {
                        for (part in parts) {
                            val on = part !in left
                            val word = words[part]
                            val text =
                                when (part) {
                                    "type" -> stringResource(R.string.shared_parts_what, word?.value.orEmpty())
                                    "concepts" -> stringResource(R.string.shared_parts_words, word?.value.orEmpty())
                                    "look" -> stringResource(R.string.shared_parts_icon)
                                    "summary", "status" -> word?.value.orEmpty()
                                    else ->
                                        if (part.startsWith("fields:") || part.startsWith("dates:")) {
                                            "${word?.label}: ${word?.value}"
                                        } else {
                                            word?.value.orEmpty()
                                        }
                                }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MinTouch)
                                    .testTag("shared-part-$part")
                                    .toggleable(on, role = Role.Checkbox) { left = if (it) left - part else left + part }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Symbol(if (on) "checkmark.circle.fill" else "circle", 20f, if (on) colors.accent else colors.textSecondary)
                                BasicText(text, Modifier.weight(1f), style = appText(15f, colors.text))
                            }
                        }
                    }
                }
                BasicText(stringResource(R.string.shared_parts_footer), style = appText(13f, colors.textSecondary))
            }
        }
    }
}

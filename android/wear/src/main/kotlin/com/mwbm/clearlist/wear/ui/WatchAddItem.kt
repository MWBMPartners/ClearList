package com.mwbm.clearlist.wear.ui

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.input.RemoteInputIntentHelper
import com.mwbm.clearlist.wear.R

/**
 * Add Item (docs/widgets/DESIGN.md §9.2, iOS `TextFieldLink("Add Item")`): the system's text input, which offers voice, the
 * keyboard and handwriting (`RemoteInputIntentHelper`). What is typed or spoken goes to [onText] as it is; the phone splits it
 * into items ("milk and eggs") and adds them where the List Rules allow.
 */
@Composable
fun rememberWatchTextInput(
    prompt: String,
    onText: (String) -> Unit,
): () -> Unit {
    val latest by rememberUpdatedState(onText)
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data
                    ?.let(::typedText)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(latest)
            }
        }
    return { launcher.launch(textRequest(prompt)) }
}

/** The key the text comes back under. */
internal const val TEXT_KEY = "clearlist.addItem"

/** The input's request: one free-text field titled [prompt]. */
internal fun textRequest(prompt: String): Intent =
    RemoteInputIntentHelper.createActionRemoteInputIntent().also {
        RemoteInputIntentHelper.putRemoteInputsExtra(it, listOf(RemoteInput.Builder(TEXT_KEY).setLabel(prompt).build()))
    }

/** What the person entered, from the input's answer. */
internal fun typedText(data: Intent): String? = RemoteInput.getResultsFromIntent(data)?.getCharSequence(TEXT_KEY)?.toString()

/** The "+" that asks for text. */
@Composable
fun WatchAddItemButton(
    askForText: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalWatchLook.current
    val label = stringResource(R.string.watch_add_item)
    FilledTonalIconButton(
        onClick = askForText,
        modifier = modifier.semantics { contentDescription = label },
        colors = look.iconButtonColors(),
    ) { Icon(painterResource(R.drawable.ic_watch_plus), contentDescription = null, modifier = Modifier.size(20.dp)) }
}

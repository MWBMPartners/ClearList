package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.featureslogic.ListLock
import com.mwbm.clearlist.core.featureslogic.ListLockReason

// Lists the AI may see (ClearList V2 A13; iOS ViewsListAbout.swift): the notice and a list's lock.

/** What is sent, before it is ever turned on: continuing is the consent. */
@Composable
public fun ListAccessNotice(
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lists_about_notice_title)) },
        text = { Text(stringResource(R.string.lists_about_notice)) },
        confirmButton = {
            TextButton(onContinue, Modifier.testTag("lists-about-continue")) { Text(stringResource(R.string.lists_about_continue)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.lists_about_cancel)) } },
    )
}

/** Why a list is as it is. */
@Composable
public fun listLockReason(lock: ListLock): String =
    stringResource(
        when {
            lock.isUnsaved && lock.isOn -> R.string.list_not_saved_unlock
            lock.isUnsaved -> R.string.list_not_saved_lock
            !lock.isOn && lock.reason == null -> R.string.list_open_plain
            !lock.isOn -> R.string.list_open_allowed
            lock.reason == ListLockReason.SHARED -> R.string.list_private_shared
            lock.reason == ListLockReason.SENSITIVE -> R.string.list_private_sensitive
            lock.reason == ListLockReason.RENAMED -> R.string.list_private_renamed
            lock.reason == ListLockReason.ONLY_HERE -> R.string.list_private_phone_only
            else -> R.string.list_private_you
        },
    )

/**
 * One list's lock: the switch, and why it is as it is. Unlocking one that is private by itself ([automatic]) asks first;
 * one kept only on this phone can't be unlocked.
 */
@Composable
public fun ListLockRow(
    position: FormRowPosition,
    name: String,
    title: String,
    lock: ListLock,
    automatic: ListLockReason?,
    onSet: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirms by rememberSaveable(name) { mutableStateOf(false) }
    FormToggleRow(
        position,
        title,
        lock.isOn,
        { on -> if (!on && automatic != null) confirms = true else onSet(on) },
        modifier = modifier,
        caption = listLockReason(lock),
        enabled = !lock.isFixed,
    )
    if (confirms) {
        AlertDialog(
            onDismissRequest = { confirms = false },
            title = { Text(stringResource(R.string.list_unlock_title, name)) },
            text = {
                Text(
                    stringResource(
                        if (automatic == ListLockReason.SHARED) R.string.list_unlock_shared else R.string.list_unlock_sensitive,
                    ),
                )
            },
            confirmButton = {
                TextButton({
                    confirms = false
                    onSet(false)
                }, Modifier.testTag("list-unlock-confirm")) { Text(stringResource(R.string.list_unlock)) }
            },
            dismissButton = { TextButton({ confirms = false }) { Text(stringResource(R.string.lists_about_cancel)) } },
        )
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.ListAlertPrefs

/**
 * Settings ▸ Shared List Alerts' choices, kept on the server for the account so every device follows them (iOS
 * `fetchListAlertPrefs` / `setListAlertPrefs`, ServicesSupabaseManager.swift:1197-1207; API_CONTRACT §3.5–3.6).
 */
public interface ListAlertPrefsStore {
    /** The account's choices; throws when they can't be read. */
    public suspend fun load(): ListAlertPrefs

    /** Saves [prefs] and returns what the server now has; throws when it couldn't be saved. */
    public suspend fun save(prefs: ListAlertPrefs): ListAlertPrefs
}

/** [ListAlertPrefsStore] over `rpc/clearlist_notification_prefs` and `rpc/clearlist_set_notification_prefs`. */
public class SupabaseListAlertPrefsStore(
    private val rpc: SupabaseRpc,
) : ListAlertPrefsStore {
    override suspend fun load(): ListAlertPrefs = rpc.fetchListAlertPrefs()

    override suspend fun save(prefs: ListAlertPrefs): ListAlertPrefs = rpc.setListAlertPrefs(prefs)
}

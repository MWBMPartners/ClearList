package com.mwbm.clearlist.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** [AppSettings] in memory, for tests. Values are kept as [StoredValue]s, so they read back as the app's store would. */
public class InMemoryAppSettings : AppSettings {
    private val values = MutableStateFlow<Map<String, Any>>(emptyMap())

    override fun <T> get(setting: AppSetting<T>): T = setting.decode(values.value[setting.key])

    override fun <T> flow(setting: AppSetting<T>): Flow<T> = values.map { setting.decode(it[setting.key]) }.distinctUntilChanged()

    override suspend fun <T> set(
        setting: AppSetting<T>,
        value: T,
    ) {
        val stored = setting.encode(value)?.value
        values.update { if (stored == null) it - setting.key else it + (setting.key to stored) }
    }

    override suspend fun remove(setting: AppSetting<*>) {
        values.update { it - setting.key }
    }

    /** Stores [raw] exactly, of any type: what a damaged or older file could hold. */
    public fun putRaw(
        key: String,
        raw: Any,
    ) {
        values.update { it + (key to raw) }
    }
}

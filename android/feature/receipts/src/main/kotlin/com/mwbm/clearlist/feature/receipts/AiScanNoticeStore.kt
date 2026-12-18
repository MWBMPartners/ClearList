package com.mwbm.clearlist.feature.receipts

import android.content.Context
import androidx.core.content.edit
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * The accounts that have continued past the one-time AI notice (GDPR sweep DEV-01; iOS keeps it in `UserDefaults`
 * under `clearlist.aiScanNotice.<account>`). A preferences file of this device, kept out of backups with the rest of
 * the account's sign-in-bound state.
 */
public class SharedPrefsAiScanNoticeStore(
    context: Context,
) : AiScanNoticeStore {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun isAccepted(scope: String): Boolean = prefs.getBoolean(KEY_PREFIX + scope, false)

    override fun accept(scope: String) {
        prefs.edit { putBoolean(KEY_PREFIX + scope, true) }
    }

    override fun forget(scope: String) {
        prefs.edit { remove(KEY_PREFIX + scope) }
    }

    public companion object {
        public const val FILE: String = "clearlist_ai_scan_notice"
        public const val KEY_PREFIX: String = "clearlist.aiScanNotice."
    }
}

/** Its own module, so a test that swaps [ReceiptsModule] keeps the notice's store. */
@Module
@InstallIn(SingletonComponent::class)
public object AiScanNoticeModule {
    @Provides
    @Singleton
    public fun aiScanNoticeStore(
        @ApplicationContext context: Context,
    ): AiScanNoticeStore = SharedPrefsAiScanNoticeStore(context)
}

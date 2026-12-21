package com.mwbm.clearlist.feature.receipts

import android.content.Context
import androidx.core.content.edit
import com.mwbm.clearlist.core.data.AiScanConsent
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

/**
 * The accounts that have continued past the one-time AI notice (GDPR sweep DEV-01; iOS keeps it in `UserDefaults`
 * under `clearlist.aiScanNotice.<account>`). A preferences file of this device, kept out of backups with the rest of
 * the account's sign-in-bound state. A pre-v2 bare boolean is left in place and treated as not current, so the
 * updated notice is shown again; [forget] removes the key.
 */
public class SharedPrefsAiScanNoticeStore(
    context: Context,
    private val clock: Clock = Clock.systemUTC(),
) : AiScanNoticeStore {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun record(scope: String): AiScanConsent? {
        val raw = prefs.all[KEY_PREFIX + scope] ?: return null
        // Legacy boolean, or any other unexpected type: re-prompt, never crash.
        val encoded = raw as? String ?: return null
        return AiScanNotice.decode(encoded)
    }

    override fun accept(scope: String) {
        val consent = AiScanConsent(accepted = true, timestampMillis = clock.millis(), noticeVersion = AiScanNotice.NOTICE_VERSION)
        prefs.edit { putString(KEY_PREFIX + scope, AiScanNotice.encode(consent)) }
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
        clock: Clock,
    ): AiScanNoticeStore = SharedPrefsAiScanNoticeStore(context, clock)
}

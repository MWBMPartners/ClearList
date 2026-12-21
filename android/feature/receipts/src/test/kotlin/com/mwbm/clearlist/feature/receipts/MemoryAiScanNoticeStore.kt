package com.mwbm.clearlist.feature.receipts

import com.mwbm.clearlist.core.data.AiScanConsent
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import java.time.Clock

/** The accounts past the AI notice, in memory. */
internal class MemoryAiScanNoticeStore(
    private val clock: Clock = Clock.systemUTC(),
) : AiScanNoticeStore {
    private val records = mutableMapOf<String, AiScanConsent>()

    override fun record(scope: String): AiScanConsent? = records[scope]

    override fun accept(scope: String) {
        records[scope] = AiScanConsent(accepted = true, timestampMillis = clock.millis(), noticeVersion = AiScanNotice.NOTICE_VERSION)
    }

    override fun forget(scope: String) {
        records -= scope
    }

    fun put(
        scope: String,
        consent: AiScanConsent,
    ) {
        records[scope] = consent
    }

    fun clear() {
        records.clear()
    }
}

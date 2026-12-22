package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Clock
import java.util.UUID

/** The person's choices about V2's Home, kept on this device (iOS `HomeFeedStore`, ServicesHomeFeed.swift). */
public class HomeFeedStore(
    private val settings: AppSettings,
    private val v2: V2Switch,
    private val clock: Clock,
) {
    private val writing = Mutex()

    public val prefs: Flow<HomeFeedPrefs> =
        settings.flow(AppSetting.HOME_FEED).distinctUntilChanged().map(HomeFeedPrefs::decode)

    public suspend fun change(edit: (HomeFeedPrefs) -> HomeFeedPrefs) {
        writing.withLock {
            try {
                settings.set(AppSetting.HOME_FEED, edit(HomeFeedPrefs.decode(settings[AppSetting.HOME_FEED])).encoded())
            } catch (_: IOException) {
                // Not saved: the card stays as it was.
            }
        }
    }

    /** Counts a list being opened, only while V2 is on: V1 has no use for it. */
    public suspend fun recordOpen(id: UUID) {
        if (!v2.isOn) return
        change { it.recordOpen(id.toString(), clock.instant()) }
    }

    /** Puts Home back as it came. Which lists are used most is kept, as it isn't a choice. */
    public suspend fun reset() {
        change { it.reset() }
    }

    public companion object {
        /** An account change or deletion: the ids and names belong to the account that left. */
        public suspend fun forget(settings: AppSettings) {
            try {
                settings.remove(AppSetting.HOME_FEED)
            } catch (_: IOException) {
                // Kept: cards are only made from the lists the next account can see.
            }
        }
    }
}

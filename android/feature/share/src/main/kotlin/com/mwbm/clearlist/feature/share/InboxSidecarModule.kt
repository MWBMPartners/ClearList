package com.mwbm.clearlist.feature.share

import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** The reader of a PDF's or image's text for the Smart Inbox sidecar (DEV-12). */
@Module
@InstallIn(SingletonComponent::class)
public interface InboxSidecarModule {
    @Binds
    public fun sidecarReader(reader: MlKitInboxSidecarReader): InboxSidecarReader
}

package com.mwbm.clearlist.core.data.inbox

/**
 * Asks for the outbox to be sent as soon as there is a network (iOS starts the background `URLSession` from the share extension).
 * The app backs it with WorkManager (`InboxUploadScheduler.enqueue`); tests record the calls.
 */
public fun interface InboxUploadTrigger {
    public fun kick()
}

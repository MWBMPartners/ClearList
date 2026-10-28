package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import java.util.UUID

/**
 * A companion-queue operation already applied (iOS `AppliedInboxOperation`,
 * `ServicesAccountLifecycle.swift`), so a batch retried after a failed
 * acknowledgement never applies twice. On Android only the Wear OS toggle
 * queue needs these (PLAN §2.3). Keyed per account scope, like iOS's markers.
 */
@Entity(tableName = "applied_inbox_operations", primaryKeys = ["accountScope", "operationID"])
public data class AppliedInboxOperationEntity(
    val operationID: UUID,
    val accountScope: String = "guest",
)

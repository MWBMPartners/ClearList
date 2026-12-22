package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.RecurringInterval
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.UUID

/** Values chosen to catch lossy storage: nanosecond instants, emoji and other scripts, money that isn't a round binary number. */
object Fixtures {
    const val ACCOUNT_A = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    const val ACCOUNT_B = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

    /** A microsecond server timestamp plus JVM-clock nanoseconds. */
    val T0: Instant = Instant.parse("2026-10-28T09:15:30.123456789Z")

    const val UNICODE_NAME = "Zoë's crème brûlée 🍮 — 家族 👨‍👩‍👧‍👦 \"party\"\n& more"

    /** Not representable exactly in binary, and the largest amount receipts keep. */
    const val AWKWARD_MONEY = 0.1 + 0.2
    const val LARGE_MONEY = 9_999_999.99

    fun id(n: Int): UUID = testId(n)

    /** A list with every field set away from its default. */
    fun fullList(
        id: UUID = id(1),
        scope: String? = ACCOUNT_A,
    ): ClearList =
        ClearList(
            id = id,
            name = UNICODE_NAME,
            listType = ListType.GIFT,
            emoji = "🎁",
            accentColorHex = "#FF2D55",
            isPinned = true,
            isArchived = true,
            isPermanent = true,
            isTemplate = true,
            eventDate = T0.plusSeconds(86_400),
            eventPlace = "Café Müller, Zürich 🇨🇭",
            createdAt = T0,
            updatedAt = T0.plusNanos(1),
            isSharedRemotely = scope != null,
            sharedAccountScope = scope,
            backupAccountScope = ACCOUNT_B,
            shareRole = ShareRole.REVOKED,
            shareOwnerId = ACCOUNT_B,
            budget = LARGE_MONEY,
            archiveReason = "Seasonal 🍂",
            completedAt = T0.plusMillis(1),
            recurrence = RecurrenceFrequency.MONTHLY,
            recurrenceWeekday = 7,
            recurrenceDay = 28,
            recurrenceHour = 23,
            recurrenceMinute = 59,
            lastResetAt = T0.minusSeconds(3_600),
            reminderEnabled = true,
            reminderHour = 6,
            reminderMinute = 45,
            reminderWeekday = 1,
            reminderDate = Instant.parse("9999-12-31T23:59:59Z"),
        )

    /** A personal list with every optional field empty. */
    fun bareList(
        id: UUID = id(2),
        name: String = "",
        updatedAt: Instant = T0,
    ): ClearList = ClearList(id = id, name = name, createdAt = T0, updatedAt = updatedAt, backupAccountScope = null)

    /** An item with every field set away from its default. */
    fun fullItem(id: UUID = id(10)): ListItem =
        ListItem(
            id = id,
            name = UNICODE_NAME,
            emoji = "🌶️",
            quantity = 1234.5678,
            unit = "kg",
            category = AisleCategory.SPICES_CONDIMENTS,
            isChecked = true,
            checkedBy = "Zoë",
            checkedAt = T0.plusSeconds(5),
            notes = "Line 1\nLine 2 ✓",
            estimatedPrice = AWKWARD_MONEY,
            isRecurring = true,
            recurringInterval = RecurringInterval.BIWEEKLY,
            recipeSource = "Grandma's 🍝",
            addedBy = "Sam",
            assignedTo = "Ana",
            assignedToUserId = ACCOUNT_B,
            dueDate = Instant.EPOCH,
            mealJson = "{}",
            mealShoppingJson = "",
            cancelByText = "2027-03-01 18:00 Europe/Lisbon assumed",
            bookingSaidJson = "{}",
            sortOrder = -3,
            createdAt = T0.plusNanos(7),
            extensionToggleSequences = mapOf("watch-1" to Long.MAX_VALUE, "widget" to 3L),
        )

    /** An item with every optional field empty. */
    fun bareItem(
        id: UUID = id(11),
        sortOrder: Int = 0,
    ): ListItem = ListItem(id = id, name = "Milk", sortOrder = sortOrder, createdAt = T0)
}

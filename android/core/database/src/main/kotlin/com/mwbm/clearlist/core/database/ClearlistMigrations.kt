package com.mwbm.clearlist.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Schema migrations, oldest first. Version 1 is the first schema. A version bump exports `schemas/…/<n>.json`, adds
 * its `Migration(n - 1, n)` here and a test that migrates a version n - 1 database with data in it
 * (`ClearlistMigrationsTest`). Never fall back to a destructive migration: the database holds the only copy of
 * personal lists.
 */
public object ClearlistMigrations {
    /**
     * Version 2 (holiday plan M1, links on items): `list_items.link`, the item's https link, null for every item that
     * was there (iOS `ListItem.link`, an optional with a default; docs/plans/designs/M1-links.md §1.3).
     */
    public val MIGRATION_1_2: Migration =
        object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `link` TEXT")
            }
        }

    /**
     * Version 3 (holiday plan M2, crossing out): `list_items.crossedOutAt` and `crossedOutBy`, null for every item that was
     * there, so none is crossed out (iOS `ListItem.crossedOutAt`/`crossedOutBy`, optionals with defaults,
     * ModelsListItem.swift:23-29; docs/plans/designs/M2-cross-out.md §1.2).
     */
    public val MIGRATION_2_3: Migration =
        object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `crossedOutAt` TEXT")
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `crossedOutBy` TEXT")
            }
        }

    /**
     * Version 4 (holiday plan M4, places and dates): `lists.eventEndDate` and the structured place's six columns, null for
     * every list that was there, so none has an end or a place (iOS `ClearList.eventEndDate`/`place*`, optionals with
     * defaults, ModelsList.swift:30-39; docs/plans/designs/M4-places-weather.md §1.3).
     */
    public val MIGRATION_3_4: Migration =
        object : Migration(3, 4) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (column in listOf(
                    "`eventEndDate` TEXT",
                    "`placeName` TEXT",
                    "`placeAddress` TEXT",
                    "`placeLatitude` REAL",
                    "`placeLongitude` REAL",
                    "`placeMapsId` TEXT",
                    "`placeTimeZoneId` TEXT",
                )) {
                    connection.execSQL("ALTER TABLE `lists` ADD COLUMN $column")
                }
            }
        }

    /**
     * Version 5 (holiday plan M5, trips): the tree's four columns on `lists` (iOS `ClearList.layout`/`parentListID`/
     * `rootListID`/`sortOrderInParent`, ModelsList.swift:153-167) with an index by root and by parent, and a plan's fourteen
     * fields on `list_items` (iOS `ListItem.startAt`…`travelModeToNext`, ModelsListItem.swift:61-89), all null for every row
     * that was there, so nothing is a trip or a plan (docs/plans/designs/M5-trips.md §1.4). Instants and ids are TEXT, as
     * `eventDate` and `id` are stored.
     */
    public val MIGRATION_4_5: Migration =
        object : Migration(4, 5) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (column in listOf("`layout` TEXT", "`parentListId` TEXT", "`rootListId` TEXT", "`sortOrderInParent` INTEGER")) {
                    connection.execSQL("ALTER TABLE `lists` ADD COLUMN $column")
                }
                for (column in listOf(
                    "`startAt` TEXT",
                    "`endAt` TEXT",
                    "`durationMinutes` INTEGER",
                    "`dayDate` TEXT",
                    "`placeName` TEXT",
                    "`placeAddress` TEXT",
                    "`placeLatitude` REAL",
                    "`placeLongitude` REAL",
                    "`placeMapsId` TEXT",
                    "`placeTimeZoneId` TEXT",
                    "`bookingRef` TEXT",
                    "`costMinor` INTEGER",
                    "`currency` TEXT",
                    "`travelModeToNext` TEXT",
                )) {
                    connection.execSQL("ALTER TABLE `list_items` ADD COLUMN $column")
                }
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_lists_accountScope_rootListId` ON `lists` (`accountScope`, `rootListId`)",
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_lists_accountScope_parentListId` ON `lists` (`accountScope`, `parentListId`)",
                )
            }
        }

    /**
     * Version 6 (holiday plan M7, bills): the five tables of personal bills (iOS `Bill`, `BillLine`, `BillParticipant`,
     * `BillClaim`, `BillSettlement`, ModelsBill.swift:19-109; docs/plans/designs/M7-bills.md §1.6), empty. Each table's and
     * index's SQL is copied verbatim from the exported `schemas/…/6.json`, so the migration and the entities can't
     * disagree. Nothing that was there changes.
     */
    public val MIGRATION_5_6: Migration =
        object : Migration(5, 6) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "CREATE TABLE IF NOT EXISTS `bills` (`id` TEXT NOT NULL, `listId` TEXT, `source` TEXT NOT NULL, " +
                        "`mode` TEXT NOT NULL, `payerParticipantId` TEXT, `currency` TEXT NOT NULL, `merchant` TEXT, " +
                        "`billDate` TEXT, `serviceMinor` INTEGER NOT NULL, `serviceSplit` TEXT NOT NULL, " +
                        "`tipMinor` INTEGER NOT NULL, `tipSplit` TEXT NOT NULL, `taxMinor` INTEGER NOT NULL, " +
                        "`taxSplit` TEXT NOT NULL, `discountMinor` INTEGER NOT NULL, `discountSplit` TEXT NOT NULL, " +
                        "`receiptTotalMinor` INTEGER, `status` TEXT NOT NULL, `closedAt` TEXT, `createdAt` TEXT NOT NULL, " +
                        "`updatedAt` TEXT NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_bills_listId` ON `bills` (`listId`)",
                    "CREATE TABLE IF NOT EXISTS `bill_lines` (`id` TEXT NOT NULL, `billId` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, `quantity` INTEGER NOT NULL, `unitPriceMinor` INTEGER, " +
                        "`totalMinor` INTEGER NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`billId`) REFERENCES `bills`(`id`) ON UPDATE CASCADE ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_bill_lines_billId` ON `bill_lines` (`billId`)",
                    "CREATE TABLE IF NOT EXISTS `bill_participants` (`id` TEXT NOT NULL, `billId` TEXT NOT NULL, " +
                        "`isMe` INTEGER NOT NULL, `guestName` TEXT, `position` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`billId`) REFERENCES `bills`(`id`) ON UPDATE CASCADE ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_bill_participants_billId` ON `bill_participants` (`billId`)",
                    "CREATE TABLE IF NOT EXISTS `bill_claims` (`lineId` TEXT NOT NULL, `participantId` TEXT NOT NULL, " +
                        "`billId` TEXT NOT NULL, `parts` INTEGER NOT NULL, `updatedAt` TEXT NOT NULL, PRIMARY KEY(`lineId`, " +
                        "`participantId`), " +
                        "FOREIGN KEY(`billId`) REFERENCES `bills`(`id`) ON UPDATE CASCADE ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_bill_claims_billId` ON `bill_claims` (`billId`)",
                    "CREATE TABLE IF NOT EXISTS `bill_settlements` (`id` TEXT NOT NULL, `listId` TEXT, `billId` TEXT, " +
                        "`fromIsMe` INTEGER NOT NULL, `fromName` TEXT, `toIsMe` INTEGER NOT NULL, `toName` TEXT, " +
                        "`amountMinor` INTEGER NOT NULL, `currency` TEXT NOT NULL, `settledAt` TEXT, " +
                        "`createdAt` TEXT NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_bill_settlements_listId` ON `bill_settlements` (`listId`)",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 7 (holiday plan M8, settle up): four optional columns on `bill_settlements`, the group of a converted settle-up or
     * of a payment past 10^9 and what was paid at which day's rates (iOS `BillSettlement`'s four optional fields,
     * docs/plans/designs/M8-balances.md §2.6, §10). Each statement is copied from the exported `schemas/.../7.json`'s table, so
     * the migration and the entity can't disagree. Existing settlements keep every value (none is in a group).
     */
    public val MIGRATION_6_7: Migration =
        object : Migration(6, 7) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `bill_settlements` ADD COLUMN `groupId` TEXT",
                    "ALTER TABLE `bill_settlements` ADD COLUMN `paidAmountMinor` INTEGER",
                    "ALTER TABLE `bill_settlements` ADD COLUMN `paidCurrency` TEXT",
                    "ALTER TABLE `bill_settlements` ADD COLUMN `fxDate` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 8 (holiday plan M9d, "I didn't have any"): `bill_claims.hadNone` (iOS `BillClaim.hadNone`, docs/plans/designs/
     * M9d-grocery-splits-optout-price.md §2.4). The statement is copied from the exported `schemas/.../8.json`'s table, so the
     * migration and the entity can't disagree. Every existing claim keeps its parts and reads as a claim (not a mark).
     */
    public val MIGRATION_7_8: Migration =
        object : Migration(7, 8) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `bill_claims` ADD COLUMN `hadNone` INTEGER NOT NULL DEFAULT 0")
            }
        }

    /**
     * Version 9 (holiday plan M9e, the link price check): an item's starting price, four nullable columns on `list_items`
     * (iOS `ListItem.linkPriceMinor`, `linkPriceCurrency`, `linkPriceAt`, `linkPriceKey`, optionals with nil defaults;
     * docs/plans/designs/M9e-link-price-check.md §2.3). Each statement is copied from the exported `schemas/.../9.json`'s
     * table, so the migration and the entity can't disagree. Every existing item keeps its fields and reads as having no
     * starting price.
     */
    public val MIGRATION_8_9: Migration =
        object : Migration(8, 9) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `list_items` ADD COLUMN `linkPriceMinor` INTEGER",
                    "ALTER TABLE `list_items` ADD COLUMN `linkPriceCurrency` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `linkPriceAt` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `linkPriceKey` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 10 (list groups and item rules, docs/groups/DESIGN.md §5.1): on `lists` the group id, the five List Rules
     * toggles, whether the list follows its group's rules and the rules' revision; on `list_items` who added and ticked an item
     * (account ids) and a tick waiting for an admin. Each statement is copied from the exported `schemas/.../10.json`'s tables,
     * so the migration and the entities can't disagree. Every existing list keeps every value, with no group and the Everyday
     * rules (the defaults), and every item reads as having no known author yet.
     */
    public val MIGRATION_9_10: Migration =
        object : Migration(9, 10) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `lists` ADD COLUMN `groupId` TEXT",
                    "ALTER TABLE `lists` ADD COLUMN `ruleMembersAdd` INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE `lists` ADD COLUMN `ruleMembersTick` INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE `lists` ADD COLUMN `ruleTickApproval` INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE `lists` ADD COLUMN `ruleMembersClear` INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE `lists` ADD COLUMN `ruleMembersDeleteOwn` INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE `lists` ADD COLUMN `rulesFollowGroup` INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE `lists` ADD COLUMN `rulesRev` INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE `list_items` ADD COLUMN `addedByUserId` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `checkedByUserId` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `tickPendingBy` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `tickPendingAt` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `tickPendingName` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 11 (ClearList V2 Phase 6, docs/clearlist-v2/ARCHITECTURE.md A6): on `list_items` a planned meal and what a meal
     * plan put on the item; on `recipes` the structured recipe and its revision on the server. Four nullable columns, each
     * statement copied from the exported `schemas/.../11.json`'s tables. Every row keeps its values and reads as having none.
     * The recipes' foreign key is as it was: V1 still deletes a list's recipes with it.
     */
    public val MIGRATION_10_11: Migration =
        object : Migration(10, 11) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `list_items` ADD COLUMN `mealJSON` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `mealShoppingJSON` TEXT",
                    "ALTER TABLE `recipes` ADD COLUMN `documentJSON` TEXT",
                    "ALTER TABLE `recipes` ADD COLUMN `sharedRevision` INTEGER",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 12 (ClearList V2 projects, docs/clearlist-v2/ARCHITECTURE.md A5): on `lists` a project's type, budget (minor
     * units and currency) and the links kept on this device. Each statement is copied from the exported `schemas/.../12.json`.
     * Every existing list keeps every value and is no project.
     */
    public val MIGRATION_11_12: Migration =
        object : Migration(11, 12) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `lists` ADD COLUMN `projectType` TEXT",
                    "ALTER TABLE `lists` ADD COLUMN `projectBudgetMinor` INTEGER",
                    "ALTER TABLE `lists` ADD COLUMN `projectBudgetCurrency` TEXT",
                    "ALTER TABLE `lists` ADD COLUMN `projectLinks` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 13 (ClearList V2 Phase 7, docs/clearlist-v2/ARCHITECTURE.md A11): on `lists` a trip's travellers and its draft of
     * where to stay (its budget is version 12's); on `list_items` a booking's cancel-by date and what its confirmation said.
     * Four nullable columns, each statement copied from the exported `schemas/.../13.json`. Every row reads as having none.
     */
    public val MIGRATION_12_13: Migration =
        object : Migration(12, 13) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `lists` ADD COLUMN `travellers` INTEGER",
                    "ALTER TABLE `lists` ADD COLUMN `stayDraftJSON` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `cancelByText` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `bookingSaidJSON` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 15 (ClearList V2 A12): what a list is for, and an item's details. Two nullable columns, each statement copied
     * from the exported `schemas/.../15.json`. Every row reads as having neither.
     */
    public val MIGRATION_14_15: Migration =
        object : Migration(14, 15) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `lists` ADD COLUMN `purpose` TEXT",
                    "ALTER TABLE `list_items` ADD COLUMN `factsJSON` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /**
     * Version 14 (ClearList V2 Phase 6, the recipe library): on `recipes` a favourite, the person's tags and their notes, each
     * statement copied from the exported `schemas/.../14.json`. They stay on this device. Every recipe reads as no favourite
     * with neither.
     */
    public val MIGRATION_13_14: Migration =
        object : Migration(13, 14) {
            override suspend fun migrate(connection: SQLiteConnection) {
                for (statement in listOf(
                    "ALTER TABLE `recipes` ADD COLUMN `isFavourite` INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE `recipes` ADD COLUMN `tagsJSON` TEXT",
                    "ALTER TABLE `recipes` ADD COLUMN `notes` TEXT",
                )) {
                    connection.execSQL(statement)
                }
            }
        }

    /** Version 16 (ClearList V2 A12, U4): the item a plain row shows, on this device only. Every row reads as its own. */
    public val MIGRATION_15_16: Migration =
        object : Migration(15, 16) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `list_items` ADD COLUMN `sameItemID` TEXT")
            }
        }

    /** Version 17 (docs/groups/DESIGN.md D46): the person's own folder for a list. No list has one yet. */
    public val MIGRATION_16_17: Migration =
        object : Migration(16, 17) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `lists` ADD COLUMN `folderId` TEXT")
            }
        }

    public val all: List<Migration> =
        listOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
        )
}

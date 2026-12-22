package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.BuiltInColumnTypeConverters
import androidx.room3.ColumnTypeConverters
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.mwbm.clearlist.core.database.dao.AisleMemoryDao
import com.mwbm.clearlist.core.database.dao.AppliedInboxOperationDao
import com.mwbm.clearlist.core.database.dao.BillDao
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.CustomEmojiMappingDao
import com.mwbm.clearlist.core.database.dao.DetectedTripDao
import com.mwbm.clearlist.core.database.dao.HouseholdMemberDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.LoyaltyCardDao
import com.mwbm.clearlist.core.database.dao.NutritionCacheDao
import com.mwbm.clearlist.core.database.dao.PurchaseHistoryDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.dao.RecipeDao
import com.mwbm.clearlist.core.database.dao.StoreLocationDao
import com.mwbm.clearlist.core.database.dao.TrackedBasketDao
import com.mwbm.clearlist.core.database.dao.UserCustomItemDao
import com.mwbm.clearlist.core.database.entity.AppliedInboxOperationEntity
import com.mwbm.clearlist.core.database.entity.BillClaimEntity
import com.mwbm.clearlist.core.database.entity.BillEntity
import com.mwbm.clearlist.core.database.entity.BillLineEntity
import com.mwbm.clearlist.core.database.entity.BillParticipantEntity
import com.mwbm.clearlist.core.database.entity.BillSettlementEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.DetectedTripEntity
import com.mwbm.clearlist.core.database.entity.HouseholdMemberEntity
import com.mwbm.clearlist.core.database.entity.LearnedStoreLayoutEntity
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.LoyaltyCardEntity
import com.mwbm.clearlist.core.database.entity.NutritionCacheEntity
import com.mwbm.clearlist.core.database.entity.PurchaseHistoryEntity
import com.mwbm.clearlist.core.database.entity.ReceiptEntity
import com.mwbm.clearlist.core.database.entity.ReceiptItemEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.database.entity.ShoppingPathRecordEntity
import com.mwbm.clearlist.core.database.entity.StoreLocationEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketEntity
import com.mwbm.clearlist.core.database.entity.TrackedBasketItemEntity
import com.mwbm.clearlist.core.database.entity.UserCustomItemEntity

/**
 * The device database: every persisted iOS model (IOS_FEATURE_INVENTORY §4).
 * Shared-list data is keyed by `(accountScope, id)`; everything else is
 * device-only and keyed by id. Sync bookkeeping (journals, cursors, pending
 * deletes, backup ledgers) lives in preferences, as iOS keeps it in
 * UserDefaults. Each schema version is exported to `schemas/`; a version bump
 * adds its migration to [ClearlistMigrations].
 */
@Database(
    entities = [
        ClearListEntity::class,
        ListItemEntity::class,
        ListItemPhotoEntity::class,
        RecipeEntity::class,
        PurchaseHistoryEntity::class,
        ReceiptEntity::class,
        ReceiptItemEntity::class,
        LoyaltyCardEntity::class,
        HouseholdMemberEntity::class,
        TrackedBasketEntity::class,
        TrackedBasketItemEntity::class,
        UserCustomItemEntity::class,
        DetectedTripEntity::class,
        NutritionCacheEntity::class,
        ShoppingPathRecordEntity::class,
        LearnedStoreLayoutEntity::class,
        CustomEmojiMappingEntity::class,
        StoreLocationEntity::class,
        AppliedInboxOperationEntity::class,
        // Personal bills (holiday plan M7 §1.6): version 6.
        BillEntity::class,
        BillLineEntity::class,
        BillParticipantEntity::class,
        BillClaimEntity::class,
        BillSettlementEntity::class,
    ],
    version = ClearlistDatabase.VERSION,
    exportSchema = true,
)
@ColumnTypeConverters(
    ColumnConverters::class,
    // Ids are lowercase TEXT and enums their iOS raw values, never Room's BLOB ids or enum names.
    builtInColumnTypeConverters =
        BuiltInColumnTypeConverters(
            enums = BuiltInColumnTypeConverters.State.DISABLED,
            uuid = BuiltInColumnTypeConverters.State.DISABLED,
        ),
)
public abstract class ClearlistDatabase : RoomDatabase() {
    public abstract fun clearListDao(): ClearListDao

    public abstract fun listItemDao(): ListItemDao

    public abstract fun recipeDao(): RecipeDao

    public abstract fun purchaseHistoryDao(): PurchaseHistoryDao

    public abstract fun receiptDao(): ReceiptDao

    public abstract fun loyaltyCardDao(): LoyaltyCardDao

    public abstract fun householdMemberDao(): HouseholdMemberDao

    public abstract fun trackedBasketDao(): TrackedBasketDao

    public abstract fun userCustomItemDao(): UserCustomItemDao

    public abstract fun detectedTripDao(): DetectedTripDao

    public abstract fun nutritionCacheDao(): NutritionCacheDao

    public abstract fun aisleMemoryDao(): AisleMemoryDao

    public abstract fun customEmojiMappingDao(): CustomEmojiMappingDao

    public abstract fun storeLocationDao(): StoreLocationDao

    public abstract fun appliedInboxOperationDao(): AppliedInboxOperationDao

    public abstract fun billDao(): BillDao

    public companion object {
        public const val VERSION: Int = 13
        public const val FILE_NAME: String = "clearlist.db"

        /**
         * The app's database file, in write-ahead-log mode, on the platform
         * SQLite. A schema change without its migration fails to open rather
         * than wiping the user's lists. [callbacks] run as Room opens it, after
         * any migration and before any query (the app's restore check is one).
         */
        public fun open(
            context: Context,
            vararg callbacks: RoomDatabase.Callback,
        ): ClearlistDatabase =
            Room
                .databaseBuilder(context.applicationContext, ClearlistDatabase::class.java, FILE_NAME)
                .setDriver(AndroidSQLiteDriver())
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*ClearlistMigrations.all.toTypedArray())
                .apply { callbacks.forEach(::addCallback) }
                .build()
    }
}

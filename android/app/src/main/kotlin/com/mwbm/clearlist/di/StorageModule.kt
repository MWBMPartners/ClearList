package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.RestoredInstall
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.data.HouseholdStore
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.LoyaltyCardStore
import com.mwbm.clearlist.core.data.NutritionCacheStore
import com.mwbm.clearlist.core.data.RecentReceipts
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomHomeCardsStore
import com.mwbm.clearlist.core.database.RoomHouseholdStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomLoyaltyCardStore
import com.mwbm.clearlist.core.database.RoomNutritionCacheStore
import com.mwbm.clearlist.core.database.RoomRecentReceipts
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.dao.AisleMemoryDao
import com.mwbm.clearlist.core.database.dao.AppliedInboxOperationDao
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
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore
import com.mwbm.clearlist.core.datastore.EncryptedAnthropicKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedInviteTokenStore
import com.mwbm.clearlist.core.datastore.EncryptedPkceVerifierStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import com.mwbm.clearlist.core.datastore.EncryptedSessionStore
import com.mwbm.clearlist.core.datastore.KeystoreSecretKey
import com.mwbm.clearlist.core.datastore.SecretKeyProvider
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.PkceVerifierStore
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import javax.inject.Singleton

/**
 * The database and its DAOs, and the stores built on them. One database per
 * process (iOS has one `ModelContainer`), opened after [RestoredInstall] has
 * checked for restored data, which it settles as the database opens.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun restoredInstall(
        @ApplicationContext context: Context,
    ): RestoredInstall = RestoredInstall.forApp(context)

    @Provides
    @Singleton
    fun database(
        @ApplicationContext context: Context,
        restore: RestoredInstall,
    ): ClearlistDatabase = ClearlistDatabase.open(context, restore.databaseCallback)

    @Provides fun clearListDao(db: ClearlistDatabase): ClearListDao = db.clearListDao()

    @Provides fun listItemDao(db: ClearlistDatabase): ListItemDao = db.listItemDao()

    @Provides fun recipeDao(db: ClearlistDatabase): RecipeDao = db.recipeDao()

    @Provides fun purchaseHistoryDao(db: ClearlistDatabase): PurchaseHistoryDao = db.purchaseHistoryDao()

    @Provides fun receiptDao(db: ClearlistDatabase): ReceiptDao = db.receiptDao()

    @Provides fun loyaltyCardDao(db: ClearlistDatabase): LoyaltyCardDao = db.loyaltyCardDao()

    @Provides fun householdMemberDao(db: ClearlistDatabase): HouseholdMemberDao = db.householdMemberDao()

    @Provides fun trackedBasketDao(db: ClearlistDatabase): TrackedBasketDao = db.trackedBasketDao()

    @Provides fun userCustomItemDao(db: ClearlistDatabase): UserCustomItemDao = db.userCustomItemDao()

    @Provides fun detectedTripDao(db: ClearlistDatabase): DetectedTripDao = db.detectedTripDao()

    @Provides fun nutritionCacheDao(db: ClearlistDatabase): NutritionCacheDao = db.nutritionCacheDao()

    @Provides fun aisleMemoryDao(db: ClearlistDatabase): AisleMemoryDao = db.aisleMemoryDao()

    @Provides fun customEmojiMappingDao(db: ClearlistDatabase): CustomEmojiMappingDao = db.customEmojiMappingDao()

    @Provides fun storeLocationDao(db: ClearlistDatabase): StoreLocationDao = db.storeLocationDao()

    @Provides fun appliedInboxOperationDao(db: ClearlistDatabase): AppliedInboxOperationDao = db.appliedInboxOperationDao()

    @Provides
    @Singleton
    fun sharedListStore(db: ClearlistDatabase): SharedListStore = RoomSharedListStore(db)

    @Provides
    @Singleton
    fun nutritionCacheStore(db: ClearlistDatabase): NutritionCacheStore = RoomNutritionCacheStore(db)

    /** The lists and items the screens show and write (through `ListRepository`). */
    @Provides
    @Singleton
    fun listStore(db: ClearlistDatabase): ListStore = RoomListStore(db)

    @Provides
    @Singleton
    fun rememberedEmoji(db: ClearlistDatabase): RememberedEmoji = RoomRememberedEmoji(db)

    /** Home's cards: the newest receipt (Buy Again) and the trips to offer packing lists for. */
    @Provides
    @Singleton
    fun homeCardsStore(db: ClearlistDatabase): HomeCardsStore = RoomHomeCardsStore(db)

    /** The newest receipts, for New List's suggested budget. */
    @Provides
    @Singleton
    fun recentReceipts(db: ClearlistDatabase): RecentReceipts = RoomRecentReceipts(db)

    /** Settings ▸ Loyalty Cards' cards (Analytics and the receipt review read the same table). */
    @Provides
    @Singleton
    fun loyaltyCardStore(db: ClearlistDatabase): LoyaltyCardStore = RoomLoyaltyCardStore(db)

    /** Settings ▸ Household's members (a list's people, Analytics and the receipt review read the same table). */
    @Provides
    @Singleton
    fun householdStore(
        db: ClearlistDatabase,
        clock: Clock,
    ): HouseholdStore = RoomHouseholdStore(db, clock::instant)
}

/**
 * Preferences and settings (iOS UserDefaults) and the encrypted secrets (iOS
 * Keychain), one of each per process. Both DataStore stores have their files
 * read when first injected, as iOS reads UserDefaults at launch, so their
 * reads never wait afterwards. [StorageOpening] reads them and the secrets
 * together on the storage threads from the first injection of either, so
 * that first injection waits for the slowest read, not all of them in turn.
 */
@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    @Provides
    @Singleton
    fun storageOpening(
        restore: RestoredInstall,
        @StorageScope scope: CoroutineScope,
        secrets: EncryptedSecretStore,
    ): StorageOpening =
        StorageOpening(
            scope,
            openPreferences = { DataStorePreferenceStore.open(restore.dataStoreDirectory, scope) },
            openSettings = { DataStoreAppSettings.open(restore.dataStoreDirectory, scope) },
            warmSecrets = secrets::warmUp,
        )

    @Provides
    @Singleton
    fun preferenceStore(opening: StorageOpening): PreferenceStore = opening.preferences()

    @Provides
    @Singleton
    fun appSettings(opening: StorageOpening): AppSettings = opening.settings()

    @Provides
    @Singleton
    fun aiSettings(settings: AppSettings): AiSettings = AiSettings(settings)

    @Provides
    @Singleton
    fun secretStore(
        @ApplicationContext context: Context,
        @StorageScope scope: CoroutineScope,
        key: SecretKeyProvider,
    ): EncryptedSecretStore = EncryptedSecretStore(EncryptedSecretStore.defaultFile(context), scope, key)

    @Provides
    @Singleton
    fun sessionStore(secrets: EncryptedSecretStore): SessionStore = EncryptedSessionStore(secrets)

    @Provides
    @Singleton
    fun inviteTokenStore(secrets: EncryptedSecretStore): InviteTokenStore = EncryptedInviteTokenStore(secrets)

    @Provides
    @Singleton
    fun anthropicKeyStore(secrets: EncryptedSecretStore): AnthropicKeyStore = EncryptedAnthropicKeyStore(secrets)

    @Provides
    @Singleton
    fun pkceVerifierStore(secrets: EncryptedSecretStore): PkceVerifierStore = EncryptedPkceVerifierStore(secrets)
}

/** The Android Keystore key secrets are sealed with. Robolectric has no Keystore, so tests replace this module. */
@Module
@InstallIn(SingletonComponent::class)
object SecretKeyModule {
    @Provides
    fun secretKey(): SecretKeyProvider = KeystoreSecretKey
}

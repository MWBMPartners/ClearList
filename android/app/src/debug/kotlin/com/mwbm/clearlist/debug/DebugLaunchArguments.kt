package com.mwbm.clearlist.debug

import android.os.Bundle
import com.mwbm.clearlist.LaunchArguments
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.CustomEmojiMappingDao
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.CustomEmojiMapping
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.time.Clock
import javax.inject.Inject

/**
 * The debug build's launch arguments, the iOS debug build's as intent extras (no iOS code involved):
 *
 *     adb shell am start -n com.mwbm.clearlist/.MainActivity \
 *         --es ClearlistStyle tint --es clearlist.colorScheme dark --es ClearlistGallery home
 *
 * `ClearlistStyle` (native, ledger, tint, soft, compact) and `clearlist.colorScheme` (system, light, dark) are saved
 * as the Settings choices are; `ClearlistGallery` adds the style gallery's lists once (iOS `StyleGallery.seedIfNeeded`:
 * skipped when "Things to do with the LOML" is already there), with the ring's remembered emoji, and makes its
 * Groceries the starter so no other is seeded.
 */
class DebugLaunchArguments
    @Inject
    constructor(
        private val settings: AppSettings,
        private val store: ListStore,
        private val emoji: CustomEmojiMappingDao,
        private val auth: AuthClient,
        private val clock: Clock,
    ) : LaunchArguments {
        override suspend fun apply(extras: Bundle?) {
            if (extras == null) return
            AppStyle.fromRaw(extras.getString(STYLE))?.let { settings.set(AppSetting.APP_STYLE, it) }
            AppColorScheme.fromRaw(extras.getString(COLOR_SCHEME))?.let { settings.set(AppSetting.COLOR_SCHEME, it) }
            if (extras.getString(GALLERY) != null) seedGallery()
        }

        private suspend fun seedGallery() {
            val scope = auth.account.value.lease.scope
            val existing = store.activeLists(scope).first() + store.archivedLists(scope).first()
            if (existing.any { it.name == StyleGallery.LOVED_NAME }) return
            val backup = if (auth.isAuthenticated) auth.accountScope else ClearList.UNASSIGNED_SCOPE
            val seed = StyleGallery.home(clock.instant(), backup)
            for (list in seed.lists) store.insertList(list, seed.items.getValue(list.id))
            emoji.upsert(
                CustomEmojiMapping(
                    itemName = EmojiMemory.key(StyleGallery.ENGAGED_ITEM),
                    emoji = StyleGallery.ENGAGED_EMOJI,
                    updatedAt = clock.instant(),
                ).toEntity(),
            )
            settings.set(
                AppSetting.NATIVE_GROCERY_LIST_ID,
                seed.groceries.id
                    .toString()
                    .uppercase(),
            )
        }

        private companion object {
            const val STYLE = "ClearlistStyle"
            const val COLOR_SCHEME = "clearlist.colorScheme"
            const val GALLERY = "ClearlistGallery"
        }
    }

@Module
@InstallIn(SingletonComponent::class)
object LaunchArgumentsModule {
    @Provides
    fun launchArguments(arguments: DebugLaunchArguments): LaunchArguments = arguments
}

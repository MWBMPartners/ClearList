package com.mwbm.clearlist.debug

import android.os.Bundle
import com.mwbm.clearlist.LaunchArguments
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Release builds ignore launch arguments. */
@Module
@InstallIn(SingletonComponent::class)
object LaunchArgumentsModule {
    @Provides
    fun launchArguments(): LaunchArguments =
        object : LaunchArguments {
            override suspend fun apply(extras: Bundle?) = Unit
        }
}

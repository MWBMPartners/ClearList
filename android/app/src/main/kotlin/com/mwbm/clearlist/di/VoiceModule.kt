package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.SpeechRecognition
import com.mwbm.clearlist.core.platform.AndroidSpeechRecognition
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * The add bar's dictation (iOS `VoiceInputService`): Android's speech recogniser, on the device where it can be. Not a
 * singleton: each list screen's dictation has a recogniser of its own, as each iOS `AddItemPanel` has its service.
 */
@Module
@InstallIn(SingletonComponent::class)
object VoiceModule {
    @Provides
    fun speechRecognition(
        @ApplicationContext context: Context,
    ): SpeechRecognition = AndroidSpeechRecognition(context)
}

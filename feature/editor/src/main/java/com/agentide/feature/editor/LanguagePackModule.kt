package com.agentide.feature.editor

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/** DI for the installable language packs (v0.24.0). */
@Module
@InstallIn(SingletonComponent::class)
object LanguagePackModule {

    @Provides
    @Singleton
    fun provideLanguagePackStore(
        @ApplicationContext context: Context,
    ): LanguagePackStore {
        val downloader = OkHttpLanguagePackDownloader()
        return LanguagePackStore(
            packsDir = File(context.filesDir, LanguagePackStore.DIR_NAME),
            downloader = downloader::invoke,
        )
    }
}

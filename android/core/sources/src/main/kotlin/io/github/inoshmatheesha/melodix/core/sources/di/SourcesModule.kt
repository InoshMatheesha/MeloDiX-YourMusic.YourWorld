package io.github.inoshmatheesha.melodix.core.sources.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.inoshmatheesha.melodix.core.sources.MusicSource
import io.github.inoshmatheesha.melodix.core.sources.soundcloud.SoundCloudSource
import io.github.inoshmatheesha.melodix.core.sources.youtube.YouTubeMusicSource

/** Registers every music source. To add one, add a line here (and to MusicSources.ORDER). */
@Module
@InstallIn(SingletonComponent::class)
interface SourcesModule {

    @Binds
    @IntoSet
    fun youTubeMusic(source: YouTubeMusicSource): MusicSource

    @Binds
    @IntoSet
    fun soundCloud(source: SoundCloudSource): MusicSource
}

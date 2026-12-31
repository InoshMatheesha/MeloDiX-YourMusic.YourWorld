package io.github.inoshmatheesha.melodix.core.data.di

import io.github.inoshmatheesha.melodix.core.data.db.DailyStatsDao
import io.github.inoshmatheesha.melodix.core.data.db.LyricsDao
import io.github.inoshmatheesha.melodix.core.data.wrapped.ListeningLog
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import androidx.room.Room
import dagger.Binds
import io.github.inoshmatheesha.melodix.core.data.db.AlbumDao
import io.github.inoshmatheesha.melodix.core.data.db.DownloadDao
import io.github.inoshmatheesha.melodix.core.data.db.LikedDao
import io.github.inoshmatheesha.melodix.core.data.db.MelodixDatabase
import io.github.inoshmatheesha.melodix.core.data.db.Migrations
import io.github.inoshmatheesha.melodix.core.data.db.PlaylistDao
import io.github.inoshmatheesha.melodix.core.data.download.OfflineFiles
import io.github.inoshmatheesha.melodix.core.model.OfflineAudio
import io.github.inoshmatheesha.melodix.core.data.db.PlayDao
import io.github.inoshmatheesha.melodix.core.data.db.ShelfDao
import io.github.inoshmatheesha.melodix.core.model.PlayLog
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import io.github.inoshmatheesha.melodix.core.model.StationFeed
import io.github.inoshmatheesha.melodix.core.data.radio.RadioStations
import io.github.inoshmatheesha.melodix.core.data.sync.SyncStore
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    /** The app's small settings file (recent searches, preferences). Read lazily, off the main thread. */
    @Provides
    @Singleton
    fun preferences(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("melodix") }

    /** The database. Room opens it on first use, off the main thread. */
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): MelodixDatabase =
        Room.databaseBuilder(context, MelodixDatabase::class.java, "melodix.db")
            .addMigrations(*Migrations.all)
            .build()

    @Provides
    fun plays(db: MelodixDatabase): PlayDao = db.plays()

    @Provides
    fun shelves(db: MelodixDatabase): ShelfDao = db.shelves()

    @Provides
    fun liked(db: MelodixDatabase): LikedDao = db.liked()

    @Provides
    fun playlists(db: MelodixDatabase): PlaylistDao = db.playlists()

    @Provides
    fun downloads(db: MelodixDatabase): DownloadDao = db.downloads()

    @Provides
    fun albums(db: MelodixDatabase): AlbumDao = db.albums()

    @Provides
    fun lyrics(db: MelodixDatabase): LyricsDao = db.lyrics()

    @Provides
    fun dailyStats(db: MelodixDatabase): DailyStatsDao = db.dailyStats()

    /** Sync state stays out of backups: a phone restored from one must not pass for the old phone. */
    @Provides
    @Singleton
    fun syncStore(@ApplicationContext context: Context): SyncStore = SyncStore(context.noBackupFilesDir.resolve("sync"))
}

@Module
@InstallIn(SingletonComponent::class)
interface DataBindings {
    /** The player writes listens into the play history. */
    @Binds
    fun playLog(log: ListeningLog): PlayLog

    /** The player plays downloads and the phone's own music from their files. */
    @Binds
    fun offlineAudio(files: OfflineFiles): OfflineAudio

    /** The player reads the streaming quality and the crossfade from the settings. */
    @Binds
    fun playbackPrefs(settings: SettingsRepository): PlaybackPrefs

    /** A radio station on air picks the songs that keep the queue going. */
    @Binds
    fun stationFeed(radio: RadioStations): StationFeed
}

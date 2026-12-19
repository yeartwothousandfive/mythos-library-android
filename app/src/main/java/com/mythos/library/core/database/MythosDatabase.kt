package com.mythos.library.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Database(
    entities = [
        BookEntity::class,
        BookFileEntity::class,
        ReadingProgressEntity::class,
        AnnotationEntity::class,
        CollectionEntity::class,
        SeriesEntity::class,
        SmartShelfEntity::class,
        DownloadEntity::class,
        SyncOutboxEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MythosDatabase : RoomDatabase() {
    abstract fun mythosDao(): MythosDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideMythosDatabase(@ApplicationContext context: Context): MythosDatabase =
        Room.databaseBuilder(
            context,
            MythosDatabase::class.java,
            "mythos_library.db",
        ).build()

    @Provides
    fun provideMythosDao(db: MythosDatabase): MythosDao = db.mythosDao()
}

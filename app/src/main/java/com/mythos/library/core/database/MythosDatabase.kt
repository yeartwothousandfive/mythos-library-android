package com.mythos.library.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    version = 2,
    exportSchema = true,
)
abstract class MythosDatabase : RoomDatabase() {
    abstract fun mythosDao(): MythosDao

    companion object {
        /**
         * Migrates `annotations` from single-column primary key (`id`) to composite primary key
         * (`type`, `id`) because bookmarks, highlights, and notes use separate auto-increment IDs
         * on the server.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `annotations_new` (
                        `id` INTEGER NOT NULL,
                        `bookId` INTEGER NOT NULL,
                        `bookFileId` INTEGER,
                        `type` TEXT NOT NULL,
                        `format` TEXT,
                        `label` TEXT,
                        `title` TEXT,
                        `body` TEXT,
                        `selectedText` TEXT,
                        `color` TEXT,
                        `note` TEXT,
                        `positionJson` TEXT,
                        `locationLabel` TEXT,
                        `createdAt` TEXT,
                        `updatedAt` TEXT,
                        PRIMARY KEY(`type`, `id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO `annotations_new` (
                        `id`, `bookId`, `bookFileId`, `type`, `format`, `label`, `title`, `body`,
                        `selectedText`, `color`, `note`, `positionJson`, `locationLabel`, `createdAt`, `updatedAt`
                    )
                    SELECT
                        `id`, `bookId`, `bookFileId`, `type`, `format`, `label`, `title`, `body`,
                        `selectedText`, `color`, `note`, `positionJson`, `locationLabel`, `createdAt`, `updatedAt`
                    FROM `annotations`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `annotations`")
                db.execSQL("ALTER TABLE `annotations_new` RENAME TO `annotations`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_annotations_bookId` ON `annotations` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_annotations_type` ON `annotations` (`type`)")
            }
        }
    }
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
        )
            .addMigrations(MythosDatabase.MIGRATION_1_2)
            .build()

    @Provides
    fun provideMythosDao(db: MythosDatabase): MythosDao = db.mythosDao()
}

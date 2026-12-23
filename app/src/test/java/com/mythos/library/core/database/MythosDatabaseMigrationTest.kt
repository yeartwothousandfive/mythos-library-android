package com.mythos.library.core.database

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Verifies [MythosDatabase.MIGRATION_1_2]: the annotations table moves from a single-column
 * primary key (`id`) to the composite key (`type`, `id`) without losing rows.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class MythosDatabaseMigrationTest {

    private lateinit var context: Context
    private val dbName = "migration-1-2-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migrationFromVersion1KeepsRowsAndAllowsSameIdPerType() {
        // 1. Create a version-2 database, then reshape it into the version-1 layout.
        val v2 = openRoom()
        v2.openHelper.writableDatabase
        runBlocking {
            v2.mythosDao().upsertBooks(
                listOf(
                    BookEntity(id = 42L, title = "Dune", authorsDisplay = "Frank Herbert", hasCover = true),
                ),
            )
            v2.mythosDao().upsertReadingProgress(
                listOf(
                    ReadingProgressEntity(
                        bookId = 42L,
                        format = "EPUB",
                        positionJson = """{"chapter":3,"offset":10}""",
                        updatedAt = "2026-12-20 11:16:35",
                    ),
                ),
            )
        }
        v2.close()

        downgradeAnnotationsToVersion1()

        // 2. Reopen with the migration: Room validates the resulting schema against the entities.
        val migrated = openRoom(MythosDatabase.MIGRATION_1_2)
        try {
            runBlocking {
                val annotations = migrated.mythosDao().observeAllAnnotations().first()
                assertEquals(3, annotations.size)
                assertEquals(
                    setOf("bookmark" to 1L, "highlight" to 2L, "note" to 3L),
                    annotations.map { it.type to it.id }.toSet(),
                )
                val highlight = annotations.first { it.type == "highlight" }
                assertEquals("A distant star rose above the silent sea.", highlight.selectedText)
                assertEquals(42L, highlight.bookId)

                val progress = migrated.mythosDao().getProgressForBookFormat(42L, "EPUB")
                assertNotNull("Reading progress must survive the migration", progress)
                assertEquals("""{"chapter":3,"offset":10}""", progress!!.positionJson)
                assertNotNull(migrated.mythosDao().observeBook(42L).first())

                // The new composite key allows the same numeric id for another type.
                migrated.mythosDao().upsertAnnotations(
                    listOf(
                        AnnotationEntity(
                            id = 1L,
                            bookId = 42L,
                            type = "highlight",
                            selectedText = "Same id, different type",
                        ),
                    ),
                )
                val afterInsert = migrated.mythosDao().observeAllAnnotations().first()
                assertEquals(4, afterInsert.size)
                assertEquals(2, afterInsert.count { it.id == 1L })
            }
        } finally {
            migrated.close()
        }
    }

    private fun openRoom(vararg migrations: Migration): MythosDatabase =
        Room.databaseBuilder(context, MythosDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .apply { if (migrations.isNotEmpty()) addMigrations(*migrations) }
            .build()

    /**
     * Replaces the version-2 annotations table with the version-1 shape (single primary key)
     * and marks the database as version 1, seeding one row per annotation type.
     */
    private fun downgradeAnnotationsToVersion1() {
        val raw = SQLiteDatabase.openDatabase(
            context.getDatabasePath(dbName).path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        raw.use { db ->
            db.execSQL("DROP INDEX IF EXISTS `index_annotations_bookId`")
            db.execSQL("DROP INDEX IF EXISTS `index_annotations_type`")
            db.execSQL("ALTER TABLE `annotations` RENAME TO `annotations_v2`")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `annotations` (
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
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_annotations_bookId` ON `annotations` (`bookId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_annotations_type` ON `annotations` (`type`)")
            db.execSQL(
                """
                INSERT INTO `annotations` (`id`, `bookId`, `type`, `selectedText`, `createdAt`)
                VALUES
                    (1, 42, 'bookmark', NULL, '2026-12-01 10:00:00'),
                    (2, 42, 'highlight', 'A distant star rose above the silent sea.', '2026-12-02 10:00:00'),
                    (3, 42, 'note', NULL, '2026-12-03 10:00:00')
                """.trimIndent(),
            )
            db.execSQL("DROP TABLE `annotations_v2`")
            db.execSQL("DELETE FROM `room_master_table`")
            db.version = 1
        }
    }
}

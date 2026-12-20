package com.mythos.library

import com.mythos.library.core.network.BookDetailDto
import com.mythos.library.core.sync.SyncMappers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMappersTest {

    @Test
    fun parsesMySqlIntegerAndJsonBooleanFlexibly() {
        assertTrue(SyncMappers.parseFlexibleBoolean(JsonPrimitive(1)))
        assertTrue(SyncMappers.parseFlexibleBoolean(JsonPrimitive(true)))
        assertTrue(SyncMappers.parseFlexibleBoolean(JsonPrimitive("1")))
        assertFalse(SyncMappers.parseFlexibleBoolean(JsonPrimitive(0)))
        assertFalse(SyncMappers.parseFlexibleBoolean(JsonPrimitive(false)))
        assertFalse(SyncMappers.parseFlexibleBoolean(null))
    }

    @Test
    fun extractsAuthorNamesFromBothStringsAndObjects() {
        val names = SyncMappers.extractNames(
            listOf(
                JsonPrimitive("Ursula K. Le Guin"),
                JsonObject(mapOf("id" to JsonPrimitive(2), "name" to JsonPrimitive("Frank Herbert"))),
            ),
        )
        assertEquals(listOf("Ursula K. Le Guin", "Frank Herbert"), names)
    }

    @Test
    fun mapsBookDetailDtoToEntityCleanly() {
        val dto = BookDetailDto(
            id = 42L,
            title = "Dune",
            authors = listOf(JsonPrimitive("Frank Herbert")),
            isFavorite = JsonPrimitive(1),
            hasCover = true,
            coverUrl = "/api/v1/books/42/cover",
        )
        val entity = SyncMappers.toBookEntity(dto)
        assertEquals(42L, entity.id)
        assertEquals("Frank Herbert", entity.authorsDisplay)
        assertTrue(entity.isFavorite)
        assertEquals("1.0 MB", SyncMappers.formatBytes(1024L * 1024L))
    }

    @Test
    fun preventsStaleSyncSnapshotFromDowngradingNewerProgressTimestamp() {
        assertTrue(SyncMappers.shouldOverwriteProgress(null, "2026-12-20 11:16:35"))
        assertTrue(SyncMappers.shouldOverwriteProgress("", "2026-12-20 11:16:35"))
        assertTrue(SyncMappers.shouldOverwriteProgress("2026-12-20 11:16:35", "2026-12-20 11:16:39"))
        assertTrue(SyncMappers.shouldOverwriteProgress("2026-12-20 11:16:39", "2026-12-20T11:16:39Z"))
        assertFalse(SyncMappers.shouldOverwriteProgress("2026-12-20 11:16:39", "2026-12-20 11:16:35"))
        assertFalse(SyncMappers.shouldOverwriteProgress("2026-12-20 11:16:39", ""))
    }

    @Test
    fun picksLatestUtcTimestampAcrossSqlAndIsoFormats() {
        assertNull(SyncMappers.latestTimestamp(null, ""))
        assertEquals("2026-12-20 11:16:39", SyncMappers.latestTimestamp(null, "2026-12-20 11:16:39"))
        assertEquals("2026-12-20 11:16:39", SyncMappers.latestTimestamp("2026-12-20 11:16:35", "2026-12-20 11:16:39"))
        assertEquals("2026-12-20T11:16:40Z", SyncMappers.latestTimestamp("2026-12-20 11:16:39", "2026-12-20T11:16:40Z"))
    }
}

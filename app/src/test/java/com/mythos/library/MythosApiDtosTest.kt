package com.mythos.library

import com.mythos.library.core.network.FileSourceResponseDto
import com.mythos.library.core.network.SaveProgressResponseDto
import com.mythos.library.core.network.SyncResponseDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MythosApiDtosTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun deserializesSyncSnapshotWithExistingBookIds() {
        val raw = """
            {
              "ok": true,
              "full_sync": true,
              "server_time_utc": "2026-12-19T16:00:00Z",
              "existing_book_ids": [1, 2, 3],
              "books": [
                {
                  "id": 1,
                  "title": "A Wizard of Earthsea",
                  "reading_status": "reading",
                  "has_cover": true,
                  "cover_url": "/api/v1/books/1/cover",
                  "files": [
                    {
                      "id": 10,
                      "format": "epub",
                      "original_filename": "earthsea.epub",
                      "mime_type": "application/epub+zip",
                      "file_size_bytes": 524288,
                      "sha256_checksum": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                      "is_primary": 1
                    }
                  ],
                  "progress_by_format": {
                    "epub": {
                      "book_file_id": 10,
                      "format": "epub",
                      "position": { "cfi": "epubcfi(/6/4!/4/2/1:0)", "sectionIndex": 2, "fraction": 0.42 },
                      "location_label": "Chapter 2",
                      "progress_percent": 42.0,
                      "updated_at": "2026-12-19 15:59:00"
                    }
                  }
                }
              ],
              "storage": { "used_bytes": 524288, "quota_bytes": 10200547328, "max_upload_bytes": 209715200 }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<SyncResponseDto>(raw)
        assertTrue(parsed.ok)
        assertEquals(listOf(1L, 2L, 3L), parsed.existingBookIds)
        assertEquals(1, parsed.books.size)
        assertEquals("A Wizard of Earthsea", parsed.books.first().title)
        assertEquals(42.0, parsed.books.first().progressByFormat["epub"]?.progressPercent)
    }

    @Test
    fun deserializesConflictProgressResponse() {
        val raw = """
            {
              "ok": false,
              "conflict": true,
              "server_progress": {
                "format": "pdf",
                "position": { "page": 88, "zoom": 1.25 },
                "location_label": "Page 88",
                "progress_percent": 68.5,
                "updated_at": "2026-12-19 16:00:00"
              }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<SaveProgressResponseDto>(raw)
        assertFalse(parsed.ok)
        assertTrue(parsed.conflict)
        assertEquals(68.5, parsed.serverProgress?.progressPercent)
    }

    @Test
    fun deserializesFileSourceWithRequiresAuthFlag() {
        val raw = """
            {
              "ok": true,
              "url": "https://r2.example.com/signed",
              "requires_auth": false,
              "size": 1024,
              "format": "epub",
              "filename": "book.epub",
              "mime": "application/epub+zip",
              "sha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
            }
        """.trimIndent()

        val parsed = json.decodeFromString<FileSourceResponseDto>(raw)
        assertTrue(parsed.ok)
        assertFalse(parsed.requiresAuth)
        assertEquals("epub", parsed.format)
    }
}

package com.mythos.library

import com.mythos.library.core.network.BookAnnotationsResponseDto
import com.mythos.library.core.network.DeleteAnnotationResponseDto
import com.mythos.library.core.network.FileSourceResponseDto
import com.mythos.library.core.network.HighlightResponseDto
import com.mythos.library.core.network.NoteResponseDto
import com.mythos.library.core.network.SaveProgressResponseDto
import com.mythos.library.core.network.SyncResponseDto
import com.mythos.library.core.network.UpdateHighlightRequestDto
import com.mythos.library.core.network.UpdateNoteRequestDto
import com.mythos.library.core.network.UploadInitResponseDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MythosApiDtosTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        coerceInputValues = true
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

    @Test
    fun deserializesPhpEmptyArraysAndMySqlQuirksInSyncPayload() {
        val raw = """
            {
              "ok": 1,
              "full_sync": 0,
              "server_time_utc": "2026-12-19T17:03:48Z",
              "existing_book_ids": [210002, 210003],
              "books": [
                {
                  "id": 210002,
                  "title": "Book With Empty PHP Progress Array",
                  "series_volume": "",
                  "personal_rating": "",
                  "reading_status": null,
                  "has_cover": 1,
                  "cover_url": "/api/v1/books/210002/cover",
                  "authors": { "0": "Author One", "2": { "name": "Author Two" } },
                  "progress_by_format": []
                },
                {
                  "id": 210003,
                  "title": "Book With Encoded Position And Nulls",
                  "has_cover": 0,
                  "progress_by_format": {
                    "pdf": {
                      "book_file_id": 99,
                      "format": "pdf",
                      "position": "{\"page\":5,\"zoom\":1.0}",
                      "progress_percent": "25.5",
                      "updated_at": null
                    },
                    "epub": {
                      "format": "epub",
                      "position": [],
                      "progress_percent": ""
                    }
                  }
                }
              ],
              "annotations": [],
              "reader_preferences": [],
              "storage": []
            }
        """.trimIndent()

        val parsed = json.decodeFromString<SyncResponseDto>(raw)
        assertTrue(parsed.ok)
        assertEquals(false, parsed.fullSync)
        assertEquals(2, parsed.books.size)

        val first = parsed.books[0]
        assertEquals(210002L, first.id)
        assertTrue(first.hasCover)
        assertNull(first.seriesVolume)
        assertNull(first.personalRating)
        assertEquals("not_started", first.readingStatus)
        assertTrue(first.progressByFormat.isEmpty())
        assertEquals(2, first.authors.size)

        val second = parsed.books[1]
        assertFalse(second.hasCover)
        assertEquals(25.5, second.progressByFormat["pdf"]?.progressPercent)
        assertEquals("5", second.progressByFormat["pdf"]?.position?.get("page")?.toString())
        assertEquals("", second.progressByFormat["pdf"]?.updatedAt)
        assertNull(second.progressByFormat["epub"]?.position)
        assertNull(second.progressByFormat["epub"]?.progressPercent)

        assertNull(parsed.readerPreferences)
        assertTrue(parsed.annotations.bookmarks.isEmpty())
        assertEquals(0L, parsed.storage.usedBytes)
    }

    @Test
    fun deserializesUploadInitAndConflictResponsesWithEmptyPhpArrays() {
        val uploadInitRaw = """
            {
              "ok": 1,
              "upload_id": "up_123",
              "upload_url": "/api/v1/uploads/up_123",
              "requires_auth": 1,
              "headers": []
            }
        """.trimIndent()
        val uploadInit = json.decodeFromString<UploadInitResponseDto>(uploadInitRaw)
        assertTrue(uploadInit.ok)
        assertTrue(uploadInit.requiresAuth)
        assertTrue(uploadInit.headers.isEmpty())

        val progressRespRaw = """
            {
              "ok": false,
              "conflict": false,
              "server_progress": []
            }
        """.trimIndent()
        val progressResp = json.decodeFromString<SaveProgressResponseDto>(progressRespRaw)
        assertFalse(progressResp.ok)
        assertNull(progressResp.serverProgress)
    }

    @Test
    fun serializesAndDeserializesAnnotationDtosWithEmptyNoteAndTitleClearing() {
        val updateHl = json.encodeToString(UpdateHighlightRequestDto(color = "sage", note = ""))
        assertTrue(updateHl.contains("\"color\":\"sage\""))
        assertTrue(updateHl.contains("\"note\":\"\""))

        val updateNote = json.encodeToString(UpdateNoteRequestDto(title = "", body = "Updated thought"))
        assertTrue(updateNote.contains("\"title\":\"\""))
        assertTrue(updateNote.contains("\"body\":\"Updated thought\""))

        val hlResp = json.decodeFromString<HighlightResponseDto>(
            """
            {
              "ok": true,
              "highlight": {
                "id": 7,
                "book_id": 2,
                "book_file_id": 11,
                "format": "epub",
                "selected_text": "Memorable quote",
                "color": "violet",
                "note": "My commentary",
                "position": {"cfi": "epubcfi(/6/2!/4/2,/1:0,/1:15)", "sectionIndex": 0, "fraction": 0.12},
                "location_label": "Chapter 1",
                "created_at": "2026-12-20 12:00:00",
                "updated_at": "2026-12-20 12:00:00"
              }
            }
            """.trimIndent(),
        )
        assertTrue(hlResp.ok)
        assertEquals("violet", hlResp.highlight?.color)
        assertEquals("Memorable quote", hlResp.highlight?.selectedText)

        val emptyNoteResp = json.decodeFromString<NoteResponseDto>("""{"ok": false, "note": [], "error": "Invalid"}""")
        assertFalse(emptyNoteResp.ok)
        assertNull(emptyNoteResp.note)

        val bookAnnResp = json.decodeFromString<BookAnnotationsResponseDto>("""{"ok": 1, "book_id": 2, "annotations": []}""")
        assertTrue(bookAnnResp.ok)
        assertTrue(bookAnnResp.annotations.highlights.isEmpty())

        val delResp = json.decodeFromString<DeleteAnnotationResponseDto>("""{"ok": true, "deleted_id": 7}""")
        assertTrue(delResp.ok)
        assertEquals(7L, delResp.deletedId)
    }

    @Test
    fun syncResponseDistinguishesAbsentFieldsFromEmptyCollections() {
        val absent = json.decodeFromString<SyncResponseDto>("""{"ok": true}""")
        assertTrue(absent.ok)
        assertNull(absent.fullSync)
        assertNull(absent.existingBookIds)
        assertNull(absent.collections)
        assertNull(absent.series)
        assertNull(absent.smartShelves)

        val explicitEmpty =
            json.decodeFromString<SyncResponseDto>(
                """{"ok": true, "full_sync": 1, "existing_book_ids": [], "collections": []}""",
            )
        assertEquals(true, explicitEmpty.fullSync)
        assertEquals(emptyList<Long>(), explicitEmpty.existingBookIds)
        assertEquals(emptyList<Any>(), explicitEmpty.collections)
    }
}

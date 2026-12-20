package com.mythos.library.core.network

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

interface MythosApiService {

    @GET
    suspend fun health(@Url url: String): Response<HealthResponseDto>

    @POST
    suspend fun login(
        @Url url: String,
        @Body body: MobileLoginRequestDto,
    ): Response<MobileLoginResponseDto>

    @GET("/api/v1/auth/me")
    suspend fun me(): Response<AuthMeResponseDto>

    @POST("/api/v1/auth/logout")
    suspend fun logout(): Response<SimpleOkResponseDto>

    @GET("/api/v1/sync")
    suspend fun sync(@Query("since") sinceUtc: String? = null): Response<SyncResponseDto>

    @POST("/api/v1/books/{id}/favorite")
    suspend fun toggleFavorite(@Path("id") bookId: Long): Response<SimpleOkResponseDto>

    @POST("/api/v1/books/{id}/status")
    suspend fun updateStatus(
        @Path("id") bookId: Long,
        @Body body: Map<String, String>,
    ): Response<SimpleOkResponseDto>

    @POST("/api/v1/books/{id}/rating")
    suspend fun updateRating(
        @Path("id") bookId: Long,
        @Body body: Map<String, Int?>,
    ): Response<SimpleOkResponseDto>

    @DELETE("/api/v1/books/{id}")
    suspend fun deleteBook(@Path("id") bookId: Long): Response<SimpleOkResponseDto>

    @GET("/api/v1/books/{id}/files/{fileId}/source")
    suspend fun fileSource(
        @Path("id") bookId: Long,
        @Path("fileId") fileId: Long,
    ): Response<FileSourceResponseDto>

    @POST("/api/v1/books/{id}/progress")
    suspend fun saveProgress(
        @Path("id") bookId: Long,
        @Body body: SaveProgressRequestDto,
    ): Response<SaveProgressResponseDto>

    @GET("/api/v1/books/{id}/annotations")
    suspend fun listBookAnnotations(
        @Path("id") bookId: Long,
        @Query("format") format: String? = null,
    ): Response<BookAnnotationsResponseDto>

    @POST("/api/v1/books/{id}/bookmarks")
    suspend fun createBookmark(
        @Path("id") bookId: Long,
        @Body body: CreateBookmarkRequestDto,
    ): Response<CreateBookmarkResponseDto>

    @PATCH("/api/v1/books/{id}/bookmarks/{itemId}")
    suspend fun updateBookmark(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
        @Body body: UpdateBookmarkRequestDto,
    ): Response<CreateBookmarkResponseDto>

    @DELETE("/api/v1/books/{id}/bookmarks/{itemId}")
    suspend fun deleteBookmark(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
    ): Response<DeleteAnnotationResponseDto>

    @POST("/api/v1/books/{id}/highlights")
    suspend fun createHighlight(
        @Path("id") bookId: Long,
        @Body body: CreateHighlightRequestDto,
    ): Response<HighlightResponseDto>

    @PATCH("/api/v1/books/{id}/highlights/{itemId}")
    suspend fun updateHighlight(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
        @Body body: UpdateHighlightRequestDto,
    ): Response<HighlightResponseDto>

    @DELETE("/api/v1/books/{id}/highlights/{itemId}")
    suspend fun deleteHighlight(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
    ): Response<DeleteAnnotationResponseDto>

    @POST("/api/v1/books/{id}/notes")
    suspend fun createNote(
        @Path("id") bookId: Long,
        @Body body: CreateNoteRequestDto,
    ): Response<NoteResponseDto>

    @PATCH("/api/v1/books/{id}/notes/{itemId}")
    suspend fun updateNote(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
        @Body body: UpdateNoteRequestDto,
    ): Response<NoteResponseDto>

    @DELETE("/api/v1/books/{id}/notes/{itemId}")
    suspend fun deleteNote(
        @Path("id") bookId: Long,
        @Path("itemId") itemId: Long,
    ): Response<DeleteAnnotationResponseDto>

    @POST("/api/v1/uploads/init")
    suspend fun uploadInit(@Body body: UploadInitRequestDto): Response<UploadInitResponseDto>

    @POST("/api/v1/uploads/complete")
    suspend fun uploadComplete(@Body body: UploadCompleteRequestDto): Response<UploadCompleteResponseDto>

    @POST("/api/v1/uploads/abort")
    suspend fun uploadAbort(@Body body: UploadAbortRequestDto): Response<SimpleOkResponseDto>
}

package com.mythos.library.core.transfer

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mythos.library.MainActivity
import com.mythos.library.MythosApp
import com.mythos.library.R
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.common.toHexString
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookFileEntity
import com.mythos.library.core.database.DownloadEntity
import com.mythos.library.core.database.MythosDao
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogRedactor
import com.mythos.library.core.network.ApiClient
import com.mythos.library.core.network.MythosApiInterceptor
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.network.StorageClient
import com.mythos.library.core.network.UploadAbortRequestDto
import com.mythos.library.core.network.UploadCompleteRequestDto
import com.mythos.library.core.network.UploadInitRequestDto
import com.mythos.library.core.sync.SyncManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class PendingUploadCandidate(
    val uri: Uri,
    val mimeType: String?,
    val displayFilename: String,
    val uploadFilename: String,
    val declaredSizeBytes: Long?,
)

data class StagedUpload(
    val cachePath: String,
    val originalFilename: String,
    val sizeBytes: Long,
    val sha256: String,
)

@Singleton
class TransferManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val dao: MythosDao,
        private val logger: AppLogger,
    ) {
        fun booksRootDir(): File = File(context.filesDir, "books").apply { mkdirs() }

        fun uploadStagingDir(): File = File(context.cacheDir, "upload_staging").apply { mkdirs() }

        fun localBookFile(
            bookId: Long,
            fileId: Long,
            format: String,
        ): File {
            val dir = File(booksRootDir(), bookId.toString()).apply { mkdirs() }
            val cleanExt = format.lowercase().replace(NON_ALNUM_REGEX, "")
            return File(dir, "$fileId.$cleanExt")
        }

        suspend fun enqueueDownload(
            bookId: Long,
            file: BookFileEntity,
            bookTitle: String,
        ) {
            val target = localBookFile(bookId, file.id, file.format)
            dao.upsertDownload(
                DownloadEntity(
                    fileId = file.id,
                    bookId = bookId,
                    format = file.format,
                    localPath = target.absolutePath,
                    sha256 = file.sha256Checksum,
                    totalBytes = file.fileSizeBytes,
                    downloadedBytes = 0L,
                    status = STATUS_QUEUED,
                    errorMessage = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                ),
            )

            val input =
                Data
                    .Builder()
                    .putLong(DownloadBookWorker.KEY_BOOK_ID, bookId)
                    .putLong(DownloadBookWorker.KEY_FILE_ID, file.id)
                    .putString(DownloadBookWorker.KEY_FORMAT, file.format)
                    .putString(DownloadBookWorker.KEY_TITLE, bookTitle)
                    .putString(DownloadBookWorker.KEY_EXPECTED_SHA, file.sha256Checksum)
                    .putLong(DownloadBookWorker.KEY_TOTAL_BYTES, file.fileSizeBytes)
                    .build()

            val request =
                OneTimeWorkRequestBuilder<DownloadBookWorker>()
                    .setInputData(input)
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                downloadWorkName(file.id),
                ExistingWorkPolicy.REPLACE,
                request,
            )
            logger.i("Transfer", "Queued download bookId=$bookId fileId=${file.id} (${file.format.uppercase()})")
        }

        suspend fun removeLocalDownload(download: DownloadEntity) {
            WorkManager.getInstance(context).cancelUniqueWork(downloadWorkName(download.fileId))
            withContext(Dispatchers.IO) {
                val target = File(download.localPath)
                target.delete()
                File("${download.localPath}.part").delete()
                target.parentFile?.listFiles()?.forEach { candidate ->
                    if (candidate.name.startsWith("${target.name}.") && candidate.name.endsWith(".part")) {
                        candidate.delete()
                    }
                }
            }
            dao.upsertDownload(
                download.copy(
                    status = STATUS_REMOVED,
                    downloadedBytes = 0L,
                    errorMessage = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                ),
            )
            logger.i("Transfer", "Removed offline copy bookId=${download.bookId} fileId=${download.fileId}")
        }

        /**
         * Validates a `content://` URI and resolves its display metadata without copying bytes
         * to disk, so the UI can show a confirmation dialog before staging.
         */
        suspend fun inspectContentUriForUpload(
            uri: Uri,
            mimeTypeHint: String? = null,
        ): Result<PendingUploadCandidate> =
            withContext(Dispatchers.IO) {
                runCatching {
                    validateIncomingUploadUri(uri)
                    val (rawName, declaredSize) = queryContentMetadata(uri)
                    if (declaredSize != null && declaredSize > MAX_STAGED_UPLOAD_BYTES) {
                        throw IllegalArgumentException(
                            "File exceeds maximum upload size (${MAX_STAGED_UPLOAD_BYTES / (1024 * 1024)} MB).",
                        )
                    }
                    val effectiveMime = resolveEffectiveMimeType(uri, mimeTypeHint)
                    val resolved = UploadFormatResolver.resolve(rawName, effectiveMime).getOrThrow()
                    PendingUploadCandidate(
                        uri = uri,
                        mimeType = effectiveMime,
                        displayFilename = resolved.displayFilename,
                        uploadFilename = resolved.uploadFilename,
                        declaredSizeBytes = declaredSize,
                    )
                }.onFailure { err ->
                    logger.w("Transfer", "Rejected incoming upload candidate: ${err.shortMessage()}")
                }
            }

        /**
         * Safely streams a validated `content://` URI (after user confirmation) into app cache
         * while enforcing [MAX_STAGED_UPLOAD_BYTES] and computing its SHA-256 digest.
         */
        suspend fun stageContentUriForUpload(
            uri: Uri,
            mimeTypeHint: String? = null,
        ): Result<StagedUpload> =
            withContext(Dispatchers.IO) {
                runCatching {
                    validateIncomingUploadUri(uri)
                    val (rawName, declaredSize) = queryContentMetadata(uri)
                    if (declaredSize != null && declaredSize > MAX_STAGED_UPLOAD_BYTES) {
                        throw IllegalArgumentException(
                            "File exceeds maximum upload size (${MAX_STAGED_UPLOAD_BYTES / (1024 * 1024)} MB).",
                        )
                    }
                    val effectiveMime = resolveEffectiveMimeType(uri, mimeTypeHint)
                    val resolved = UploadFormatResolver.resolve(rawName, effectiveMime).getOrThrow()
                    val filename = resolved.displayFilename
                    val uploadFilename = resolved.uploadFilename
                    val uploadExt = resolved.uploadExtension

                    val stagingDir = uploadStagingDir()
                    val tempFile =
                        File(stagingDir, "stage_${System.currentTimeMillis()}_${filename.hashCode()}.$uploadExt")
                    val digest = MessageDigest.getInstance("SHA-256")
                    var totalBytes = 0L

                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    totalBytes += read
                                    if (totalBytes > MAX_STAGED_UPLOAD_BYTES) {
                                        throw IllegalArgumentException(
                                            "File exceeds maximum upload size (${MAX_STAGED_UPLOAD_BYTES / (1024 * 1024)} MB).",
                                        )
                                    }
                                    output.write(buffer, 0, read)
                                    digest.update(buffer, 0, read)
                                }
                            }
                        } ?: error("Unable to read selected file.")

                        if (totalBytes <= 0L) {
                            error("Selected file is empty.")
                        }
                    } catch (err: Throwable) {
                        tempFile.delete()
                        throw err
                    }

                    val shaHex = digest.digest().toHexString()
                    val fileLabel = LogRedactor.formatFileDescriptor(uploadExt, totalBytes)
                    logger.i("Transfer", "Staged upload $fileLabel (sha256=${shaHex.take(12)}…)")
                    StagedUpload(
                        cachePath = tempFile.absolutePath,
                        originalFilename = uploadFilename,
                        sizeBytes = totalBytes,
                        sha256 = shaHex,
                    )
                }.onFailure { err ->
                    logger.e("Transfer", "Failed to stage upload URI: ${err.shortMessage()}", err)
                }
            }

        suspend fun clearStagedUploads() {
            runCatching { WorkManager.getInstance(context).cancelAllWorkByTag(UPLOAD_WORK_TAG) }
            withContext(Dispatchers.IO) {
                File(context.cacheDir, "upload_staging").deleteRecursively()
            }
        }

        fun enqueueUpload(staged: StagedUpload) {
            val input =
                Data
                    .Builder()
                    .putString(UploadBookWorker.KEY_CACHE_PATH, staged.cachePath)
                    .putString(UploadBookWorker.KEY_FILENAME, staged.originalFilename)
                    .putLong(UploadBookWorker.KEY_SIZE_BYTES, staged.sizeBytes)
                    .putString(UploadBookWorker.KEY_SHA256, staged.sha256)
                    .build()

            val request =
                OneTimeWorkRequestBuilder<UploadBookWorker>()
                    .setInputData(input)
                    .addTag(UPLOAD_WORK_TAG)
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()

            WorkManager.getInstance(context).enqueue(request)
            logger.i(
                "Transfer",
                "Queued upload ${LogRedactor.formatFileDescriptor(staged.originalFilename, staged.sizeBytes)}",
            )
        }

        fun buildExternalOpenIntent(
            file: File,
            format: String,
        ): Intent {
            val safeMimeType = externalMimeTypeForFormat(format)
            val contentUri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
            val baseIntent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, safeMimeType)
                    clipData = ClipData.newRawUri("", contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            return Intent.createChooser(baseIntent, "Open with").apply {
                putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf<Parcelable>(ComponentName(context, MainActivity::class.java)),
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        private fun validateIncomingUploadUri(uri: Uri) {
            if (!UploadFormatResolver.isAllowedContentUri(uri, context.packageName)) {
                throw SecurityException("Only external content:// URIs are supported for upload.")
            }
        }

        private fun resolveEffectiveMimeType(
            uri: Uri,
            mimeTypeHint: String?,
        ): String? {
            if (UploadFormatResolver.extensionForMimeType(mimeTypeHint) != null) {
                return mimeTypeHint
            }
            val resolverType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (UploadFormatResolver.extensionForMimeType(resolverType) != null) {
                return resolverType
            }
            return mimeTypeHint ?: resolverType
        }

        private fun queryContentMetadata(uri: Uri): Pair<String?, Long?> {
            var displayName: String? = null
            var declaredSize: Long? = null
            runCatching {
                context.contentResolver
                    .query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                                displayName = c.getString(nameIdx)?.takeIf { it.isNotBlank() }
                            }
                            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                                declaredSize = c.getLong(sizeIdx).takeIf { it >= 0L }
                            }
                        }
                    }
            }
            if (displayName == null) {
                displayName = uri.lastPathSegment?.substringAfterLast('/')
            }
            return displayName to declaredSize
        }

        companion object {
            const val STATUS_QUEUED = "QUEUED"
            const val STATUS_DOWNLOADING = "DOWNLOADING"
            const val STATUS_COMPLETED = "COMPLETED"
            const val STATUS_FAILED = "FAILED"
            const val STATUS_REMOVED = "REMOVED"
            const val UPLOAD_WORK_TAG = "mythos_upload"
            const val MAX_STAGED_UPLOAD_BYTES = 250L * 1024L * 1024L
            val SUPPORTED_UPLOAD_FORMATS = UploadFormatResolver.SUPPORTED_UPLOAD_FORMATS
            private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")

            private val FORMAT_TO_EXTERNAL_MIME: Map<String, String> =
                mapOf(
                    "epub" to "application/epub+zip",
                    "pdf" to "application/pdf",
                    "cbz" to "application/vnd.comicbook+zip",
                    "cbr" to "application/vnd.comicbook-rar",
                    "mobi" to "application/x-mobipocket-ebook",
                    "azw" to "application/vnd.amazon.ebook",
                    "azw3" to "application/x-mobi8-ebook",
                    "txt" to "text/plain",
                )

            fun externalMimeTypeForFormat(format: String?): String {
                val clean =
                    format
                        ?.trim()
                        ?.lowercase()
                        ?.removePrefix(".")
                        .orEmpty()
                return FORMAT_TO_EXTERNAL_MIME[clean] ?: "application/octet-stream"
            }

            internal fun downloadWorkName(fileId: Long): String = "download_file_$fileId"

            fun downloadProgressFraction(
                downloadedBytes: Long,
                totalBytes: Long,
            ): Float = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

            /**
             * Resolves the best completed offline [DownloadEntity] matching an [AnnotationEntity]'s
             * preferred fileId or format, falling back to any ready local file for that book.
             */
            fun findReadyDownloadForAnnotation(
                downloads: List<DownloadEntity>,
                annotation: AnnotationEntity,
            ): DownloadEntity? {
                val ready =
                    downloads.filter {
                        it.bookId == annotation.bookId &&
                            it.status == STATUS_COMPLETED &&
                            File(it.localPath).exists()
                    }
                if (ready.isEmpty()) return null
                annotation.bookFileId?.let { targetId ->
                    ready.firstOrNull { it.fileId == targetId }?.let { return it }
                }
                annotation.format?.let { fmt ->
                    ready.firstOrNull { it.format.equals(fmt, ignoreCase = true) }?.let { return it }
                }
                return ready.firstOrNull()
            }

            internal fun resolveTransferUrl(rawUrl: String): String =
                if (rawUrl.startsWith("/")) {
                    "${MythosApiInterceptor.PLACEHOLDER_BASE_URL.trimEnd('/')}$rawUrl"
                } else {
                    rawUrl
                }

            /**
             * Routes a transfer request through [apiClient] only when the server explicitly requests
             * auth AND the resolved target is either relative (placeholder host) or matches the
             * configured Mythos server origin. Cross-host URLs always use [storageClient] (no Bearer).
             */
            internal fun selectTransferClient(
                resolvedUrl: String,
                requiresAuth: Boolean,
                configuredServerUrl: String,
                apiClient: OkHttpClient,
                storageClient: OkHttpClient,
            ): OkHttpClient {
                if (!requiresAuth) return storageClient
                val parsed = resolvedUrl.toHttpUrlOrNull() ?: return storageClient
                if (parsed.host == MythosApiInterceptor.PLACEHOLDER_HOST) return apiClient
                val configured = configuredServerUrl.toHttpUrlOrNull()
                return if (MythosApiInterceptor.isSameOrigin(parsed, configured)) apiClient else storageClient
            }

            internal fun buildTransferForegroundInfo(
                context: Context,
                notificationId: Int,
                title: String,
                progress: Int,
                max: Int = 100,
                indeterminate: Boolean,
            ): ForegroundInfo {
                val notification =
                    NotificationCompat
                        .Builder(context, MythosApp.CHANNEL_TRANSFERS)
                        .setSmallIcon(R.drawable.ic_launcher_foreground)
                        .setContentTitle(title)
                        .setOngoing(true)
                        .setSilent(true)
                        .setProgress(max, progress, indeterminate)
                        .build()

                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(notificationId, notification)
                }
            }
        }
    }

@HiltWorker
class DownloadBookWorker
    @AssistedInject
    constructor(
        @Assisted private val appContext: Context,
        @Assisted params: WorkerParameters,
        private val api: MythosApiService,
        @ApiClient private val apiClient: OkHttpClient,
        @StorageClient private val storageClient: OkHttpClient,
        private val authStore: SecureAuthStore,
        private val dao: MythosDao,
        private val transferManager: TransferManager,
        private val logger: AppLogger,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result =
            execute(
                inputData = inputData,
                attemptId = id.toString(),
                runAttemptCount = runAttemptCount,
                api = api,
                apiClient = apiClient,
                storageClient = storageClient,
                authStore = authStore,
                dao = dao,
                transferManager = transferManager,
                logger = logger,
                onForeground = { notificationId, title, progress, max, indeterminate ->
                    runCatching {
                        setForeground(
                            TransferManager.buildTransferForegroundInfo(
                                appContext,
                                notificationId,
                                title,
                                progress,
                                max,
                                indeterminate,
                            ),
                        )
                    }
                },
            )

        companion object {
            const val KEY_BOOK_ID = "book_id"
            const val KEY_FILE_ID = "file_id"
            const val KEY_FORMAT = "format"
            const val KEY_TITLE = "title"
            const val KEY_EXPECTED_SHA = "expected_sha"
            const val KEY_TOTAL_BYTES = "total_bytes"

            internal suspend fun execute(
                inputData: Data,
                attemptId: String,
                runAttemptCount: Int,
                api: MythosApiService,
                apiClient: OkHttpClient,
                storageClient: OkHttpClient,
                authStore: SecureAuthStore,
                dao: MythosDao,
                transferManager: TransferManager,
                logger: AppLogger,
                onForeground: suspend (Int, String, Int, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
            ): Result {
                val bookId = inputData.getLong(KEY_BOOK_ID, 0L)
                val fileId = inputData.getLong(KEY_FILE_ID, 0L)
                val format = inputData.getString(KEY_FORMAT).orEmpty()
                val title = inputData.getString(KEY_TITLE).orEmpty().ifBlank { "Book" }
                val expectedSha = inputData.getString(KEY_EXPECTED_SHA).orEmpty().lowercase()
                val declaredTotal = inputData.getLong(KEY_TOTAL_BYTES, 0L)
                if (bookId <= 0L || fileId <= 0L || format.isBlank()) {
                    logger.e(
                        "Transfer",
                        "DownloadBookWorker rejected invalid input (bookId=$bookId, fileId=$fileId, format='$format')",
                    )
                    return Result.failure()
                }

                val targetFile = transferManager.localBookFile(bookId, fileId, format)
                val partFile = File("${targetFile.absolutePath}.${attemptId}_$runAttemptCount.part")
                logger.i(
                    "Transfer",
                    "Starting download bookId=$bookId fileId=$fileId (${format.uppercase()}, declared=${declaredTotal}B, attempt=${runAttemptCount + 1})",
                )

                onForeground(fileId.toInt(), "Downloading $title", 0, 100, true)

                return withContext(Dispatchers.IO) {
                    try {
                        val session = authStore.currentSession()
                        if (!session.isAuthenticated) {
                            throw IllegalStateException("Sign in required to download.")
                        }

                        val sourceRes = api.fileSource(bookId, fileId)
                        if (!sourceRes.isSuccessful) {
                            throw TransferHttpException(
                                sourceRes.code(),
                                "Server failed to prepare download URL (HTTP ${sourceRes.code()})",
                            )
                        }
                        val source = sourceRes.body()
                        if (source == null || source.url.isBlank()) {
                            throw IllegalStateException("Server returned empty download URL")
                        }

                        val totalBytes = if (source.size > 0L) source.size else declaredTotal
                        val downloadUrl = TransferManager.resolveTransferUrl(source.url)
                        val client =
                            TransferManager.selectTransferClient(
                                resolvedUrl = downloadUrl,
                                requiresAuth = source.requiresAuth,
                                configuredServerUrl = session.serverUrl,
                                apiClient = apiClient,
                                storageClient = storageClient,
                            )
                        logger.d(
                            "Transfer",
                            "Resolved download source bookId=$bookId fileId=$fileId (requiresAuth=${source.requiresAuth}, size=${totalBytes}B)",
                        )
                        val request =
                            Request
                                .Builder()
                                .url(downloadUrl)
                                .get()
                                .build()

                        dao.upsertDownload(
                            DownloadEntity(
                                fileId = fileId,
                                bookId = bookId,
                                format = format,
                                localPath = targetFile.absolutePath,
                                sha256 = expectedSha,
                                totalBytes = totalBytes,
                                downloadedBytes = 0L,
                                status = TransferManager.STATUS_DOWNLOADING,
                                errorMessage = null,
                                updatedAtEpochMs = System.currentTimeMillis(),
                            ),
                        )

                        val digest = MessageDigest.getInstance("SHA-256")
                        var bytesReadTotal = 0L
                        var lastNotifyMs = 0L

                        val call = client.newCall(request)
                        val cancelHandle =
                            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                                if (cause is CancellationException) call.cancel()
                            }
                        try {
                            call.execute().use { response ->
                                if (!response.isSuccessful) {
                                    throw TransferHttpException(
                                        response.code,
                                        "Download failed with HTTP ${response.code}",
                                    )
                                }
                                val body = response.body ?: throw IllegalStateException("Empty download body")
                                val contentLength = body.contentLength().takeIf { it > 0L } ?: totalBytes

                                body.byteStream().use { input ->
                                    FileOutputStream(partFile).use { output ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val read = input.read(buffer)
                                            if (read <= 0) break
                                            output.write(buffer, 0, read)
                                            digest.update(buffer, 0, read)
                                            bytesReadTotal += read

                                            val now = System.currentTimeMillis()
                                            if (now - lastNotifyMs >= 350L) {
                                                lastNotifyMs = now
                                                val pct =
                                                    if (contentLength > 0L) {
                                                        ((bytesReadTotal * 100) / contentLength).toInt().coerceIn(
                                                            0,
                                                            100,
                                                        )
                                                    } else {
                                                        0
                                                    }
                                                onForeground(
                                                    fileId.toInt(),
                                                    "Downloading $title",
                                                    pct,
                                                    100,
                                                    contentLength <= 0L,
                                                )
                                                dao.upsertDownload(
                                                    DownloadEntity(
                                                        fileId = fileId,
                                                        bookId = bookId,
                                                        format = format,
                                                        localPath = targetFile.absolutePath,
                                                        sha256 = expectedSha,
                                                        totalBytes = contentLength,
                                                        downloadedBytes = bytesReadTotal,
                                                        status = TransferManager.STATUS_DOWNLOADING,
                                                        errorMessage = null,
                                                        updatedAtEpochMs = now,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            cancelHandle?.dispose()
                        }

                        currentCoroutineContext().ensureActive()
                        val actualSha = digest.digest().toHexString()
                        val effectiveExpected = source.sha256.ifBlank { expectedSha }
                        DownloadIntegrity.verify(bytesReadTotal, effectiveExpected, actualSha)?.let { failure ->
                            throw IllegalStateException(failure)
                        }
                        DownloadIntegrity.moveIntoPlace(partFile, targetFile)

                        dao.upsertDownload(
                            DownloadEntity(
                                fileId = fileId,
                                bookId = bookId,
                                format = format,
                                localPath = targetFile.absolutePath,
                                sha256 = actualSha,
                                totalBytes = bytesReadTotal,
                                downloadedBytes = bytesReadTotal,
                                status = TransferManager.STATUS_COMPLETED,
                                errorMessage = null,
                                updatedAtEpochMs = System.currentTimeMillis(),
                            ),
                        )
                        logger.i("Transfer", "Download completed bookId=$bookId fileId=$fileId ($bytesReadTotal bytes)")
                        Result.success()
                    } catch (ce: CancellationException) {
                        logger.i("Transfer", "Download cancelled bookId=$bookId fileId=$fileId")
                        partFile.delete()
                        throw ce
                    } catch (e: Throwable) {
                        partFile.delete()
                        if (TransferRetryPolicy.isRetryable(e, runAttemptCount)) {
                            logger.w(
                                "Transfer",
                                "Transient download failure bookId=$bookId fileId=$fileId (attempt=${runAttemptCount + 1}); retrying: ${e.shortMessage()}",
                                e,
                            )
                            dao.upsertDownload(
                                DownloadEntity(
                                    fileId = fileId,
                                    bookId = bookId,
                                    format = format,
                                    localPath = targetFile.absolutePath,
                                    sha256 = expectedSha,
                                    totalBytes = declaredTotal,
                                    downloadedBytes = 0L,
                                    status = TransferManager.STATUS_QUEUED,
                                    errorMessage = null,
                                    updatedAtEpochMs = System.currentTimeMillis(),
                                ),
                            )
                            Result.retry()
                        } else {
                            logger.e(
                                "Transfer",
                                "Download failed bookId=$bookId fileId=$fileId: ${e.shortMessage()}",
                                e,
                            )
                            dao.upsertDownload(
                                DownloadEntity(
                                    fileId = fileId,
                                    bookId = bookId,
                                    format = format,
                                    localPath = targetFile.absolutePath,
                                    sha256 = expectedSha,
                                    totalBytes = declaredTotal,
                                    downloadedBytes = 0L,
                                    status = TransferManager.STATUS_FAILED,
                                    errorMessage = e.localizedMessage ?: "Download failed",
                                    updatedAtEpochMs = System.currentTimeMillis(),
                                ),
                            )
                            Result.failure()
                        }
                    }
                }
            }
        }
    }

@HiltWorker
class UploadBookWorker
    @AssistedInject
    constructor(
        @Assisted private val appContext: Context,
        @Assisted params: WorkerParameters,
        private val api: MythosApiService,
        @ApiClient private val apiClient: OkHttpClient,
        @StorageClient private val storageClient: OkHttpClient,
        private val authStore: SecureAuthStore,
        private val syncManager: SyncManager,
        private val logger: AppLogger,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result =
            execute(
                inputData = inputData,
                runAttemptCount = runAttemptCount,
                api = api,
                apiClient = apiClient,
                storageClient = storageClient,
                authStore = authStore,
                syncManager = syncManager,
                logger = logger,
                onForeground = { notifId, title, progress, max, indeterminate ->
                    runCatching {
                        setForeground(
                            TransferManager.buildTransferForegroundInfo(
                                appContext,
                                notifId,
                                title,
                                progress,
                                max,
                                indeterminate,
                            ),
                        )
                    }
                },
                onForegroundAsync = { notifId, title, progress, max, indeterminate ->
                    runCatching {
                        setForegroundAsync(
                            TransferManager.buildTransferForegroundInfo(
                                appContext,
                                notifId,
                                title,
                                progress,
                                max,
                                indeterminate,
                            ),
                        )
                    }
                },
            )

        companion object {
            const val KEY_CACHE_PATH = "cache_path"
            const val KEY_FILENAME = "filename"
            const val KEY_SIZE_BYTES = "size_bytes"
            const val KEY_SHA256 = "sha256"

            internal suspend fun execute(
                inputData: Data,
                runAttemptCount: Int,
                api: MythosApiService,
                apiClient: OkHttpClient,
                storageClient: OkHttpClient,
                authStore: SecureAuthStore,
                syncManager: SyncManager,
                logger: AppLogger,
                onForeground: suspend (Int, String, Int, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
                onForegroundAsync: (Int, String, Int, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
            ): Result {
                val cachePath = inputData.getString(KEY_CACHE_PATH).orEmpty()
                val filename = inputData.getString(KEY_FILENAME).orEmpty()
                val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, 0L)
                val sha256 = inputData.getString(KEY_SHA256).orEmpty()
                val file = File(cachePath)
                val fileLabel = LogRedactor.formatFileDescriptor(filename, sizeBytes)
                if (!file.exists() || filename.isBlank() || sizeBytes <= 0L) {
                    val ext = LogRedactor.extensionOnly(filename)
                    logger.e(
                        "Transfer",
                        "UploadBookWorker rejected invalid input (exists=${file.exists()}, ext=$ext, size=${sizeBytes}B)",
                    )
                    return Result.failure()
                }

                val session = authStore.currentSession()
                if (!session.isAuthenticated) {
                    logger.w("Transfer", "UploadBookWorker skipped: not authenticated ($fileLabel)")
                    return Result.failure(Data.Builder().putString("error", "Sign in required to upload.").build())
                }

                val notifId = (filename.hashCode() and 0x7FFF) + 50_000
                logger.i("Transfer", "Starting upload $fileLabel (attempt=${runAttemptCount + 1})")
                onForeground(notifId, "Uploading $filename", 0, 100, true)

                var uploadId: String? = null
                return withContext(Dispatchers.IO) {
                    try {
                        val initRes =
                            api.uploadInit(
                                UploadInitRequestDto(
                                    filename = filename,
                                    size = sizeBytes,
                                    sha256 = sha256.takeIf { it.length == 64 },
                                ),
                            )
                        val initBody = initRes.body()
                        if (!initRes.isSuccessful) {
                            throw TransferHttpException(
                                initRes.code(),
                                initBody?.error ?: "Upload init failed (HTTP ${initRes.code()})",
                            )
                        }
                        if (initBody == null || !initBody.ok || initBody.uploadId.isBlank()) {
                            throw IllegalStateException(initBody?.error ?: "Upload init rejected by server")
                        }

                        uploadId = initBody.uploadId
                        logger.d(
                            "Transfer",
                            "Upload init succeeded $fileLabel (uploadId=${initBody.uploadId}, requiresAuth=${initBody.requiresAuth})",
                        )
                        val putUrl = TransferManager.resolveTransferUrl(initBody.uploadUrl)
                        val contentType = initBody.headers["Content-Type"] ?: "application/octet-stream"
                        val streamingBody =
                            object : RequestBody() {
                                override fun contentType() = contentType.toMediaTypeOrNull()

                                override fun contentLength(): Long = sizeBytes

                                override fun writeTo(sink: BufferedSink) {
                                    var sent = 0L
                                    var lastNotify = 0L
                                    FileInputStream(file).use { input ->
                                        val buf = ByteArray(64 * 1024)
                                        while (true) {
                                            val read = input.read(buf)
                                            if (read <= 0) break
                                            sink.write(buf, 0, read)
                                            sent += read
                                            val now = System.currentTimeMillis()
                                            if (now - lastNotify >= 400L) {
                                                lastNotify = now
                                                val pct = ((sent * 100) / sizeBytes).toInt().coerceIn(0, 100)
                                                onForegroundAsync(notifId, "Uploading $filename", pct, 100, false)
                                            }
                                        }
                                    }
                                }
                            }

                        val putReqBuilder =
                            Request
                                .Builder()
                                .url(putUrl)
                                .put(streamingBody)
                        initBody.headers.forEach { (k, v) ->
                            if (!k.equals("Content-Length", ignoreCase = true)) {
                                putReqBuilder.header(k, v)
                            }
                        }

                        val client =
                            TransferManager.selectTransferClient(
                                resolvedUrl = putUrl,
                                requiresAuth = initBody.requiresAuth,
                                configuredServerUrl = session.serverUrl,
                                apiClient = apiClient,
                                storageClient = storageClient,
                            )
                        val putCall = client.newCall(putReqBuilder.build())
                        val cancelHandle =
                            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                                if (cause is CancellationException) putCall.cancel()
                            }
                        try {
                            putCall.execute().use { putRes ->
                                if (!putRes.isSuccessful) {
                                    throw TransferHttpException(
                                        putRes.code,
                                        "Storage upload failed (HTTP ${putRes.code})",
                                    )
                                }
                            }
                        } finally {
                            cancelHandle?.dispose()
                        }

                        val completeRes =
                            api.uploadComplete(
                                UploadCompleteRequestDto(
                                    uploadId = initBody.uploadId,
                                    sha256 = sha256.takeIf { it.length == 64 },
                                ),
                            )
                        val completeBody = completeRes.body()
                        if (!completeRes.isSuccessful) {
                            throw TransferHttpException(
                                completeRes.code(),
                                completeBody?.error ?: "Upload finalize failed (HTTP ${completeRes.code()})",
                            )
                        }
                        if (completeBody?.ok != true) {
                            throw IllegalStateException(completeBody?.error ?: "Upload finalize rejected by server")
                        }

                        uploadId = null // Consumed cleanly
                        file.delete()
                        logger.i(
                            "Transfer",
                            "Upload completed $fileLabel (bookId=${completeBody.bookId ?: -1L})",
                        )
                        syncManager.syncNow(forceFull = false)
                        Result.success()
                    } catch (ce: CancellationException) {
                        logger.i("Transfer", "Upload cancelled $fileLabel; preserving staged file for reschedule")
                        throw ce
                    } catch (e: Throwable) {
                        uploadId?.let { id ->
                            logger.w("Transfer", "Aborting failed uploadId=$id")
                            runCatching { api.uploadAbort(UploadAbortRequestDto(id)) }.onFailure { abortErr ->
                                logger.w("Transfer", "Upload abort failed for uploadId=$id: ${abortErr.shortMessage()}")
                            }
                        }
                        if (TransferRetryPolicy.isRetryable(e, runAttemptCount)) {
                            logger.w(
                                "Transfer",
                                "Transient upload failure $fileLabel (attempt=${runAttemptCount + 1}); keeping staged file for retry: ${e.shortMessage()}",
                                e,
                            )
                            Result.retry()
                        } else {
                            logger.e("Transfer", "Upload failed $fileLabel: ${e.shortMessage()}", e)
                            file.delete()
                            Result.failure(
                                Data.Builder().putString("error", e.localizedMessage ?: "Upload failed").build(),
                            )
                        }
                    }
                }
            }
        }
    }

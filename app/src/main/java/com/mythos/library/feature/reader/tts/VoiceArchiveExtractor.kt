package com.mythos.library.feature.reader.tts

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

data class ExtractedVoiceModel(
    val rootDir: File,
    val modelFile: File,
    val tokensFile: File,
    val espeakDataDir: File,
    val totalSizeBytes: Long,
)

/**
 * Pure-JVM extractor and validator for downloaded Sherpa-ONNX Piper `.tar.bz2` voice archives.
 * Enforces canonical path containment (tar-slip protection) and verifies that the extracted
 * model contains `.onnx`, `tokens.txt`, and `espeak-ng-data/`.
 */
object VoiceArchiveExtractor {

    private const val MAX_EXTRACTED_BYTES = 250L * 1024L * 1024L
    internal const val MAX_ARCHIVE_ENTRIES = 4_096

    fun extractTarBz2(archiveStream: InputStream, targetDir: File): ExtractedVoiceModel {
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        if (!targetDir.mkdirs()) {
            throw IOException("Could not create voice model directory: ${targetDir.absolutePath}")
        }

        val canonicalTarget = targetDir.canonicalFile
        var totalWritten = 0L
        var entryCount = 0
        val buffer = ByteArray(16 * 1024)

        BufferedInputStream(archiveStream).use { buffered ->
            BZip2CompressorInputStream(buffered).use { bz2 ->
                TarArchiveInputStream(bz2).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        entryCount++
                        if (entryCount > MAX_ARCHIVE_ENTRIES) {
                            throw IOException("Voice archive exceeded safety entry count limit ($MAX_ARCHIVE_ENTRIES)")
                        }
                        val rawName = entry.name.trimStart('/')
                        if (rawName.isEmpty()) continue

                        // Strip top-level archive folder (e.g., "vits-piper-en_US-bryce-medium-int8/...")
                        val stripped = rawName.substringAfter('/', missingDelimiterValue = "")
                        val relativePath = when {
                            stripped.isNotEmpty() -> stripped
                            entry.isDirectory -> continue
                            else -> rawName
                        }
                        if (relativePath.isEmpty()) continue

                        val destFile = File(canonicalTarget, relativePath).canonicalFile
                        val targetPrefix = canonicalTarget.path + File.separator
                        if (destFile.path != canonicalTarget.path && !destFile.path.startsWith(targetPrefix)) {
                            throw SecurityException("Blocked unsafe archive entry path: ${entry.name}")
                        }

                        if (entry.isDirectory) {
                            destFile.mkdirs()
                        } else if (entry.isFile) {
                            destFile.parentFile?.mkdirs()
                            destFile.outputStream().use { out ->
                                while (true) {
                                    val read = tar.read(buffer)
                                    if (read <= 0) break
                                    totalWritten += read
                                    if (totalWritten > MAX_EXTRACTED_BYTES) {
                                        throw IOException("Voice archive exceeded safety size limit")
                                    }
                                    out.write(buffer, 0, read)
                                }
                            }
                        }
                    }
                }
            }
        }

        return inspectInstalledDir(canonicalTarget)
            ?: throw IOException("Downloaded voice archive is missing required Piper model files (.onnx, tokens.txt, espeak-ng-data)")
    }

    /**
     * Inspects an extracted voice directory and locates the `.onnx`, `tokens.txt`, and `espeak-ng-data/`.
     * Returns null if any required file is missing or empty.
     */
    fun inspectInstalledDir(rootDir: File): ExtractedVoiceModel? {
        if (!rootDir.exists() || !rootDir.isDirectory) return null

        var modelFile: File? = null
        var tokensFile: File? = null
        var espeakDir: File? = null
        var totalSize = 0L

        for (file in rootDir.walkTopDown()) {
            if (file.isFile) {
                val len = file.length()
                totalSize += len
                if (len > 0L) {
                    if (modelFile == null && file.name.endsWith(".onnx", ignoreCase = true)) {
                        modelFile = file
                    } else if (tokensFile == null && file.name.equals("tokens.txt", ignoreCase = true)) {
                        tokensFile = file
                    }
                }
            } else if (espeakDir == null && file.isDirectory && file.name.equals("espeak-ng-data", ignoreCase = true)) {
                espeakDir = file
            }
        }

        val resolvedModel = modelFile ?: return null
        val resolvedTokens = tokensFile ?: return null
        val resolvedEspeak = espeakDir ?: return null
        if (resolvedEspeak.listFiles().isNullOrEmpty()) return null

        return ExtractedVoiceModel(
            rootDir = rootDir,
            modelFile = resolvedModel,
            tokensFile = resolvedTokens,
            espeakDataDir = resolvedEspeak,
            totalSizeBytes = totalSize,
        )
    }
}

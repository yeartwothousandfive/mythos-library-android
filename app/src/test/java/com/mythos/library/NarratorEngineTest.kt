package com.mythos.library

import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.tts.NarratorPassageExtractor
import com.mythos.library.feature.reader.tts.NarratorUiState
import com.mythos.library.feature.reader.tts.NarratorVoiceCatalog
import com.mythos.library.feature.reader.tts.VoiceArchiveExtractor
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class NarratorEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsSpeakablePassagesAndSplitsLongParagraphsOnSentences() {
        val longParagraph = buildString {
            append("The sea mist rolled across the harbor as the old ship groaned beneath the rising tide. ")
            append("Lanterns flickered along the shattered rail while eerie green flames swirled above the deck. ")
            append("Captain Duncan stood motionless beside the helm, listening to the deep mechanical rumble. ")
            append("Every timber seemed to answer his command, shuddering back to life against the dark waves. ")
            append("Far above the broken mast, a pale ribbon of sky emerged through the frozen storm clouds.")
        }
        assertTrue(longParagraph.length > NarratorPassageExtractor.MAX_PASSAGE_CHARS)

        val blocks = listOf(
            Block.Rule(),
            Block.Text(RichText("   ***   ")), // punctuation-only -> skipped
            Block.Text(RichText("\"What a fine ship, such a pity.\"")),
            Block.Image(key = "cover.jpg", alt = "Cover"),
            Block.Text(RichText(longParagraph)),
        )

        val passages = NarratorPassageExtractor.extractFromBlocks(chapterIndex = 4, blocks = blocks)
        assertTrue("Expected split passages for long paragraph", passages.size >= 3)
        assertEquals("\"What a fine ship, such a pity.\"", passages[0].text)
        assertEquals(4, passages[0].chapterIndex)
        assertEquals(2, passages[0].blockIndex)

        // Verify character offsets slice accurately back into the original block text.
        val longPassages = passages.filter { it.blockIndex == 4 }
        assertTrue(longPassages.size >= 2)
        for (p in longPassages) {
            assertEquals(p.text, longParagraph.substring(p.charStart, p.charEnd))
            assertTrue(p.text.length <= NarratorPassageExtractor.MAX_PASSAGE_CHARS)
        }
    }

    @Test
    fun mapsLocatorsAndComputesChapterTimingAndSeekTargets() {
        val passages = NarratorPassageExtractor.extractFromTxtParagraphs(
            listOf(
                "First paragraph with ten words to simulate a short utterance.",
                "Second paragraph with several more words so that playback timing advances smoothly.",
                "Third paragraph concluding this mini test chapter cleanly.",
            ),
        )
        assertEquals(3, passages.size)

        assertEquals(1, NarratorPassageExtractor.findPassageIndexForLocator(passages, Locator(0, 1, 0)))
        assertEquals(Locator(0, 2, 0), NarratorPassageExtractor.locatorForPassage(passages[2]))

        val startTiming = NarratorPassageExtractor.computeChapterTiming(passages, 0, 0f, speed = 1.0f)
        val fastTiming = NarratorPassageExtractor.computeChapterTiming(passages, 0, 0f, speed = 2.0f)
        assertEquals(0L, startTiming.elapsedMs)
        assertTrue(startTiming.totalMs > fastTiming.totalMs)

        val nextIdx = NarratorPassageExtractor.passageIndexAfterSeekDelta(
            passages = passages,
            currentIndex = 0,
            progressInPassage = 0.1f,
            deltaMs = 10_000L,
            speed = 1.0f,
        )
        assertTrue(nextIdx >= 1)

        assertEquals("00:00", NarratorPassageExtractor.formatDuration(0L))
        assertEquals("04:05", NarratorPassageExtractor.formatDuration(245_000L))
        assertEquals("1:01:02", NarratorPassageExtractor.formatDuration(3_662_000L))
    }

    @Test
    fun neuralVoiceCatalogHasUniqueIdsAndHttpsDownloads() {
        val voices = NarratorVoiceCatalog.NEURAL_VOICES
        assertTrue(voices.size >= 4)
        assertEquals(voices.size, voices.map { it.id }.toSet().size)
        for (voice in voices) {
            assertTrue(voice.displayName.isNotBlank())
            assertTrue(voice.downloadSizeMb > 0.0)
            assertTrue(voice.downloadUrl?.startsWith("https://") == true)
            assertTrue(voice.sampleUrl?.startsWith("https://") == true)
            assertNotNull(NarratorVoiceCatalog.findNeuralById(voice.id))
        }
    }

    @Test
    fun extractsValidPiperTarBz2Archive() {
        val archiveBytes = buildTarBz2(
            mapOf(
                "vits-piper-en_US-bryce-medium-int8/en_US-bryce-medium.onnx" to ByteArray(64) { 1 },
                "vits-piper-en_US-bryce-medium-int8/tokens.txt" to "a 1\nb 2\n".toByteArray(),
                "vits-piper-en_US-bryce-medium-int8/espeak-ng-data/en_dict" to ByteArray(16) { 7 },
            ),
        )
        val targetDir = tempFolder.newFolder("bryce")
        val extracted = VoiceArchiveExtractor.extractTarBz2(ByteArrayInputStream(archiveBytes), targetDir)

        assertTrue(extracted.modelFile.exists())
        assertEquals("en_US-bryce-medium.onnx", extracted.modelFile.name)
        assertEquals("tokens.txt", extracted.tokensFile.name)
        assertEquals("espeak-ng-data", extracted.espeakDataDir.name)
        assertTrue(extracted.totalSizeBytes >= 64L)
    }

    @Test(expected = SecurityException::class)
    fun rejectsTarSlipPathTraversalInVoiceArchive() {
        val maliciousBytes = buildTarBz2(
            mapOf(
                "vits-piper-bad/../../escape.txt" to "pwned".toByteArray(),
            ),
        )
        val targetDir = tempFolder.newFolder("malicious")
        VoiceArchiveExtractor.extractTarBz2(ByteArrayInputStream(maliciousBytes), targetDir)
    }

    @Test(expected = IOException::class)
    fun rejectsIncompleteVoiceArchiveMissingEspeakData() {
        val incompleteBytes = buildTarBz2(
            mapOf(
                "vits-piper-partial/model.onnx" to ByteArray(32) { 3 },
                "vits-piper-partial/tokens.txt" to "a 1\n".toByteArray(),
            ),
        )
        val targetDir = tempFolder.newFolder("incomplete")
        VoiceArchiveExtractor.extractTarBz2(ByteArrayInputStream(incompleteBytes), targetDir)
    }

    @Test
    fun inspectInstalledDirReturnsNullWhenEmpty() {
        val emptyDir = tempFolder.newFolder("empty")
        assertNull(VoiceArchiveExtractor.inspectInstalledDir(emptyDir))
    }

    @Test(expected = IOException::class)
    fun rejectsVoiceArchiveExceedingMaxEntryCount() {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bz2 ->
            TarArchiveOutputStream(bz2).use { tar ->
                for (i in 0..VoiceArchiveExtractor.MAX_ARCHIVE_ENTRIES) {
                    val entry = TarArchiveEntry("vits-piper-bomb/f$i.txt")
                    entry.size = 0L
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                }
            }
        }
        val targetDir = tempFolder.newFolder("too-many-entries")
        VoiceArchiveExtractor.extractTarBz2(ByteArrayInputStream(baos.toByteArray()), targetDir)
    }

    @Test
    fun keepsScreenAwakeOnlyWhileNarratorIsActiveAndRunning() {
        assertEquals(false, NarratorUiState(isActive = false, isPlaying = false, isPreparing = false).shouldKeepScreenAwake)
        assertEquals(false, NarratorUiState(isActive = false, isPlaying = true, isPreparing = false).shouldKeepScreenAwake)
        assertEquals(false, NarratorUiState(isActive = true, isPlaying = false, isPreparing = false).shouldKeepScreenAwake)
        assertEquals(true, NarratorUiState(isActive = true, isPlaying = true, isPreparing = false).shouldKeepScreenAwake)
        assertEquals(true, NarratorUiState(isActive = true, isPlaying = false, isPreparing = true).shouldKeepScreenAwake)
    }

    private fun buildTarBz2(files: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bz2 ->
            TarArchiveOutputStream(bz2).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, data) in files) {
                    val entry = TarArchiveEntry(name)
                    entry.size = data.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                    tar.closeArchiveEntry()
                }
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun catalogVoicesPinSha256AndEnforceHttpsHostAndVoiceIdGuards() {
        val sha256Regex = Regex("^[0-9a-f]{64}$")
        for (voice in NarratorVoiceCatalog.NEURAL_VOICES) {
            assertTrue("Missing or malformed sha256 for ${voice.id}", voice.sha256?.matches(sha256Regex) == true)
            assertTrue(
                "Unexpected model host for ${voice.id}",
                NarratorVoiceCatalog.isAllowedDownloadUrl(voice.downloadUrl),
            )
            assertTrue(
                "Unexpected sample host for ${voice.id}",
                NarratorVoiceCatalog.isAllowedSampleUrl(voice.sampleUrl),
            )
            assertTrue("Unsafe voiceId ${voice.id}", NarratorVoiceCatalog.isSafeVoiceId(voice.id))
        }

        val validDigest = "a".repeat(64)
        assertTrue(NarratorVoiceCatalog.verifyArchiveSha256(validDigest, validDigest.uppercase()))
        assertTrue(!NarratorVoiceCatalog.verifyArchiveSha256(validDigest, "b".repeat(64)))
        assertTrue(!NarratorVoiceCatalog.verifyArchiveSha256(validDigest, null))
        assertTrue(!NarratorVoiceCatalog.verifyArchiveSha256(validDigest, ""))

        assertTrue(
            !NarratorVoiceCatalog.isAllowedDownloadUrl(
                "http://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/x.tar.bz2",
            ),
        )
        assertTrue(
            !NarratorVoiceCatalog.isAllowedDownloadUrl(
                "https://evil.example.com/k2-fsa/sherpa-onnx/releases/download/tts-models/x.tar.bz2",
            ),
        )
        assertTrue(!NarratorVoiceCatalog.isAllowedSampleUrl("https://evil.example.com/piper-samples/samples/a.mp3"))

        assertTrue(!NarratorVoiceCatalog.isSafeVoiceId("../escape"))
        assertTrue(!NarratorVoiceCatalog.isSafeVoiceId("a/b"))
        assertTrue(!NarratorVoiceCatalog.isSafeVoiceId(".."))
        assertTrue(!NarratorVoiceCatalog.isSafeVoiceId("."))
        assertTrue(!NarratorVoiceCatalog.isSafeVoiceId("system:default"))
    }
}

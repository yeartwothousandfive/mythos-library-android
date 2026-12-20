package com.mythos.library

import com.mythos.library.core.common.computeInSampleSize
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.common.toHexString
import com.mythos.library.core.transfer.TransferManager
import org.junit.Assert.assertEquals
import org.junit.Test

class CommonExtensionsTest {

    @Test
    fun encodesBytesToLowercaseHexAccurately() {
        assertEquals("", byteArrayOf().toHexString())
        assertEquals("000f10ff", byteArrayOf(0x00, 0x0F, 0x10, 0xFF.toByte()).toHexString())
    }

    @Test
    fun shortMessageFallsBackToSimpleClassNameWhenMessageMissing() {
        assertEquals("Disk full", IllegalStateException("Disk full").shortMessage())
        assertEquals("IllegalArgumentException", IllegalArgumentException().shortMessage())
    }

    @Test
    fun computesPowerOfTwoDownsamplingFactorSafely() {
        assertEquals(1, computeInSampleSize(800, 600, 1600))
        assertEquals(2, computeInSampleSize(2400, 1200, 1600))
        assertEquals(4, computeInSampleSize(6400, 4800, 1600))
        assertEquals(1, computeInSampleSize(1000, 1000, 0))
    }

    @Test
    fun clampsDownloadProgressFractionSafely() {
        assertEquals(0f, TransferManager.downloadProgressFraction(0L, 0L), 0.0001f)
        assertEquals(0f, TransferManager.downloadProgressFraction(-5L, 100L), 0.0001f)
        assertEquals(0.5f, TransferManager.downloadProgressFraction(50L, 100L), 0.0001f)
        assertEquals(1f, TransferManager.downloadProgressFraction(250L, 100L), 0.0001f)
    }
}

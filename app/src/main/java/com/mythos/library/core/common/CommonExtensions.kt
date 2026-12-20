package com.mythos.library.core.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build

/** Concise human-readable error description without repeating null-coalescing boilerplate. */
fun Throwable.shortMessage(): String = localizedMessage ?: javaClass.simpleName

/** Normalized Android device label used in login registration and diagnostic headers. */
fun deviceDisplayName(): String =
    listOfNotNull(Build.MANUFACTURER, Build.MODEL)
        .joinToString(" ")
        .trim()
        .ifBlank { "Android" }

private val HEX_CHARS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
)

/** Lowercase hex encoding without allocating a formatted String per byte. */
fun ByteArray.toHexString(): String {
    val chars = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[v ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(chars)
}

/**
 * Decodes an image byte array downsampled by a power-of-2 factor so neither dimension exceeds
 * [maxDimension] pixels, avoiding unnecessary full-resolution bitmap allocations.
 */
fun decodeDownsampledBitmap(bytes: ByteArray, maxDimension: Int = 1600): Bitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )
}

internal fun computeInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
    if (maxDimension <= 0) return 1
    var sample = 1
    while (width / sample > maxDimension || height / sample > maxDimension) {
        sample *= 2
    }
    return sample
}

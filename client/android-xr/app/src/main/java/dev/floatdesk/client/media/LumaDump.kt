package dev.floatdesk.client.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Writes the brightness plane of the first decoded desktop frame to a PGM image, so that decoding
 * can be checked without a display. `DesktopCodec` uses it only when `DeskConnection` was given a
 * dump file; the codec then decodes into byte buffers and nothing is shown.
 */
internal class LumaDump(private val file: File, private val width: Int, private val height: Int) {
    /** Whether a buffer of [size] bytes holds a whole picture and not an empty or partial one. */
    fun isPicture(size: Int) = size > width * height / 2

    /** Saves output buffer [index] of [codec] unless the file already has content. */
    fun save(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        if (file.length() > 0L) return
        val buffer = codec.getOutputBuffer(index) ?: return
        val stride =
            try {
                    codec.outputFormat.getInteger(MediaFormat.KEY_STRIDE)
                } catch (_: Exception) {
                    width
                }
                .coerceAtLeast(width)
        buffer.position(info.offset)
        val luma = ByteArray(width * height)
        var sum = 0L
        var sumOfSquares = 0L
        for (row in 0 until height) {
            if (buffer.remaining() < stride) break
            for (column in 0 until width) {
                val sample = buffer.get().toInt() and 0xFF
                luma[row * width + column] = sample.toByte()
                sum += sample
                sumOfSquares += sample * sample
            }
            val padding = stride - width
            if (padding > 0 && buffer.remaining() >= padding)
                buffer.position(buffer.position() + padding)
        }
        val count = (width * height).toDouble()
        val mean = sum / count
        // A variance near zero means that the saved picture is a single flat color.
        val variance = sumOfSquares / count - mean * mean
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { stream ->
            stream.write("P5\n$width $height\n255\n".toByteArray())
            stream.write(luma)
        }
        Log.i(
            "Floatdesk",
            "saved ${file.absolutePath} bytes=${file.length()} lumaVariance=${"%.1f".format(variance)}",
        )
    }
}

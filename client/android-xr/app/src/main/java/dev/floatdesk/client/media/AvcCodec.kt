package dev.floatdesk.client.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface

/*
 * Creation and release of H.264 decoders, shared by the desktop stream (`DesktopCodec`) and the
 * per-window streams (`WindowVideo`). A headset has a small number of hardware decoder instances, so
 * every path that gives up a codec has to release it, including the paths where the codec itself
 * reports an error.
 */

/**
 * Builds a decoder format whose codec-specific data is [parameterSets], the SPS and PPS as Annex-B.
 * Both sets go into `csd-0` because the headset's decoder ignores `csd-1`.
 */
internal fun avcFormat(width: Int, height: Int, parameterSets: ByteArray): MediaFormat {
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
    format.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(parameterSets))
    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
    return format
}

/**
 * Returns a started decoder that renders to [output], or to byte buffers when [output] is null. If
 * configuring or starting throws, the codec is released before the exception continues.
 */
internal fun startAvcDecoder(format: MediaFormat, output: Surface?): MediaCodec {
    val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    try {
        codec.configure(format, output, null, 0)
        codec.start()
    } catch (error: Exception) {
        runCatching { codec.release() }
        throw error
    }
    return codec
}

/**
 * Stops and releases a codec in any state. `stop` throws once a codec has failed, which must not
 * prevent the release.
 */
internal fun MediaCodec.stopAndRelease() {
    runCatching { stop() }
    runCatching { release() }
}

package io.github.zyrouge.symphony.services.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun decodeSong(context: Context, uri: Uri, target: File, maxFrames: Long? = null) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val index = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("No audio track found.")
        extractor.selectTrack(index)
        val format = extractor.getTrackFormat(index)
        val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
        target.outputStream().buffered(65536).use { stream ->
            val writer = StereoWriter(stream, maxFrames ?: Long.MAX_VALUE)
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                val buffer = ByteBuffer.allocateDirect(1024 * 1024)
                while (!writer.full) {
                    currentCoroutineContext().ensureActive()
                    buffer.clear()
                    val count = extractor.readSampleData(buffer, 0)
                    if (count < 0) break
                    buffer.position(0)
                    buffer.limit(count)
                    writer.write(buffer, format)
                    extractor.advance()
                }
            } else {
                val codec = MediaCodec.createDecoderByType(mime)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    val info = MediaCodec.BufferInfo()
                    var exhausted = false
                    while (!writer.full) {
                        currentCoroutineContext().ensureActive()
                        if (!exhausted) {
                            val input = codec.dequeueInputBuffer(10000)
                            if (input >= 0) {
                                val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    exhausted = true
                                } else {
                                    codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val output = codec.dequeueOutputBuffer(info, 10000)
                        if (output < 0) continue
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                writer.write(checkNotNull(codec.getOutputBuffer(output)), codec.getOutputFormat(output))
                            }
                        } finally {
                            codec.releaseOutputBuffer(output, false)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                } finally {
                    codec.release()
                }
            }
            writer.finish()
        }
        check(target.length() > 0) { "The selected song is empty." }
    } finally {
        extractor.release()
    }
}

// Keep the resampling phase across decoder packets, including fractional rate ratios.
private class StereoWriter(private val stream: OutputStream, private var remaining: Long) {
    val full get() = remaining <= 0
    private val bytes = ByteBuffer.allocate(32768).order(ByteOrder.LITTLE_ENDIAN)
    private var phase = HtdemucsSpec.RATE.toLong()
    private var left = 0f
    private var right = 0f

    fun write(pcm: ByteBuffer, format: MediaFormat) {
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        require(channels in 1..2 && rate > 0) { "Choose a mono or stereo song." }
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        val size = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_16BIT -> 2
            else -> error("Unsupported PCM encoding. Try a 16-bit WAV or MP3.")
        }
        pcm.order(ByteOrder.LITTLE_ENDIAN)
        while (pcm.remaining() >= size * channels) {
            val l = if (size == 4) pcm.float * 32768f else pcm.short.toFloat()
            val r = if (channels == 1) l else if (size == 4) pcm.float * 32768f else pcm.short.toFloat()
            while (phase <= HtdemucsSpec.RATE) {
                val fraction = phase.toFloat() / HtdemucsSpec.RATE
                bytes.putShort((left + (l - left) * fraction).toPcm())
                bytes.putShort((right + (r - right) * fraction).toPcm())
                if (!bytes.hasRemaining()) finish()
                if (--remaining == 0L) return
                phase += rate
            }
            phase -= HtdemucsSpec.RATE
            left = l
            right = r
        }
    }

    fun finish() {
        stream.write(bytes.array(), 0, bytes.position())
        bytes.clear()
    }
}

internal fun Float.toPcm() = toInt().coerceIn(-32768, 32767).toShort()

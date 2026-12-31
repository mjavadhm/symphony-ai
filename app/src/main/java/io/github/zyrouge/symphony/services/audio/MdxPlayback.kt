package io.github.zyrouge.symphony.services.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal data class StemMix(val vocals: Boolean = true, val music: Boolean = true) {
    fun sample(original: Short, instrumental: Short): Short = when {
        vocals && music -> original
        vocals -> (original - instrumental).coerceIn(-32768, 32767).toShort()
        music -> instrumental
        else -> 0
    }
}

internal suspend fun playStems(
    files: MdxFiles,
    start: Long,
    mix: () -> StemMix,
    position: (Long) -> Unit,
) {
    val rate = MdxSpectrum.RATE
    val channels = AudioFormat.CHANNEL_OUT_STEREO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channels)
            .setEncoding(encoding).build())
        .setBufferSizeInBytes(maxOf(8192, AudioTrack.getMinBufferSize(rate, channels, encoding)))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    try {
        RandomAccessFile(files.original, "r").use { original ->
            RandomAccessFile(files.music, "r").use { music ->
                val total = original.length() / 4
                original.seek(start * 4)
                music.seek(start * 4)
                val a = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
                val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
                val samples = ShortArray(2048)
                var cursor = start
                fun played() = start + (track.playbackHeadPosition.toLong() and 0xffffffffL)
                track.play()
                while (cursor < total) {
                    currentCoroutineContext().ensureActive()
                    val frames = minOf(1024L, total - cursor).toInt()
                    original.readFully(a.array(), 0, frames * 4)
                    music.readFully(b.array(), 0, frames * 4)
                    a.clear()
                    b.clear()
                    val gains = mix()
                    for (i in 0 until frames * 2) samples[i] = gains.sample(a.short, b.short)
                    var written = 0
                    while (written < frames * 2) {
                        currentCoroutineContext().ensureActive()
                        val count = track.write(samples, written, frames * 2 - written, AudioTrack.WRITE_BLOCKING)
                        check(count > 0) { "Audio playback failed ($count)." }
                        written += count
                    }
                    cursor += frames
                    position(played())
                }
                while (played() < total) {
                    position(played())
                    delay(20)
                }
            }
        }
    } finally {
        track.release()
    }
}

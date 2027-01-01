package io.github.zyrouge.symphony.services.audio

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Model-independent interleaved stereo PCM16, 44.1 kHz. Never cache model predictions here. */
internal object DecodedSongCache {
    private const val LIMIT = 512L * 1024 * 1024
    private val lock = Mutex()
    private fun directory(context: Context) = File(context.cacheDir, "separation-pcm-v1")

    suspend fun prepare(
        context: Context,
        song: Uri,
        target: File,
        maxFrames: Long?,
        status: (String) -> Unit,
        knownKey: String? = null,
    ): Boolean = lock.withLock {
        status("Checking decoded audio…")
        val key = knownKey ?: try {
            fingerprint(context, song)
        } catch (_: IOException) {
            null // Some providers support MediaExtractor but not a sequential stream.
        }
        val dir = directory(context)
        if (key == null || (!dir.isDirectory && !dir.mkdirs())) {
            status("Decoding song…")
            decodeSong(context, song, target, maxFrames)
            return@withLock false
        }
        prepareFile(dir, key, target, maxFrames, LIMIT) {
            status("Decoding song…")
            decodeSong(context, song, target, maxFrames)
        }.also { if (it) status("Reusing decoded audio…") }
    }

    // Hash the compressed bytes, not the display name or URI. Providers can recycle
    // document IDs, omit modification times or return a different URI for the same file.
    suspend fun fingerprint(context: Context, song: Uri): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = context.contentResolver.openInputStream(song) ?: return null
        input.use {
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = it.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal suspend fun prepareFile(
        dir: File,
        key: String,
        target: File,
        maxFrames: Long?,
        limit: Long,
        decode: suspend () -> Unit,
    ): Boolean {
        val full = File(dir, "$key-full.pcm")
        val entry = if (maxFrames == null) full else File(dir, "$key-$maxFrames.pcm")
        // HTDemucs limits its reads to maxFrames, so a full file also serves previews.
        for (file in listOf(full, entry).distinct()) {
            val size = file.length()
            if (size > 0 && size % 4 == 0L && linkOrCopy(file, target)) {
                file.setLastModified(System.currentTimeMillis())
                return true
            }
        }
        decode()
        currentCoroutineContext().ensureActive()
        val size = target.length()
        if (size !in 1L..limit || size % 4 != 0L) return false
        if (linkOrCopy(target, entry)) {
            if (entry == full) dir.listFiles()?.filter {
                it != full && it.name.startsWith("$key-") && it.extension == "pcm"
            }?.forEach { it.delete() }
            var budget = limit - size
            dir.listFiles()?.filter { it != entry && it.extension == "pcm" }
                ?.sortedByDescending { it.lastModified() }?.forEach {
                    if (it.length() <= budget) budget -= it.length() else it.delete()
                }
        }
        return false
    }

    // Each run owns a separate pathname. Closing the test or evicting a cache entry
    // cannot invalidate the other link. Never expose partially decoded/copied audio.
    private fun linkOrCopy(from: File, to: File): Boolean {
        return try {
            val tmp = File.createTempFile("pcm-", ".part", to.parentFile)
            try {
                tmp.delete()
                try {
                    Files.createLink(tmp.toPath(), from.toPath())
                } catch (_: IOException) {
                    from.copyTo(tmp, overwrite = true)
                } catch (_: UnsupportedOperationException) {
                    from.copyTo(tmp, overwrite = true)
                }
                tmp.renameTo(to)
            } finally {
                tmp.delete()
            }
        } catch (_: IOException) {
            false
        }
    }

    suspend fun discard(context: Context, key: String) = lock.withLock {
        File(directory(context), "$key-full.pcm").delete()
    }

    suspend fun size(context: Context) = lock.withLock {
        directory(context).listFiles()?.sumOf { it.length() } ?: 0L
    }

    suspend fun clear(context: Context) = lock.withLock {
        directory(context).listFiles()?.forEach { it.delete() }
    }
}

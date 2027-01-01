package io.github.zyrouge.symphony.services.audio

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DecodedSongCacheTest {
    @Test fun previewCannotReplaceFullSongButFullCanServeBoth(@TempDir root: File) = runBlocking {
        val dir = File(root, "cache").apply { mkdir() }
        val run = File(root, "run")
        assertFalse(DecodedSongCache.prepareFile(dir, "a", run, 1, 100) {
            run.writeBytes(ByteArray(4))
        })
        run.delete()
        assertTrue(DecodedSongCache.prepareFile(dir, "a", run, 1, 100) { error("decoded twice") })
        run.delete()
        assertFalse(DecodedSongCache.prepareFile(dir, "a", run, null, 100) {
            run.writeBytes(ByteArray(20))
        })
        run.delete()
        assertTrue(DecodedSongCache.prepareFile(dir, "a", run, 1, 100) { error("full is reusable") })
        assertEquals(20L, run.length())
        assertEquals(1, dir.listFiles()!!.size)
        run.delete()
        assertTrue(DecodedSongCache.prepareFile(dir, "a", run, null, 100) { error("decoded twice") })
    }

    @Test fun failedDecodesAreNotPublishedAndEvictionKeepsActiveRun(@TempDir root: File) = runBlocking {
        val dir = File(root, "cache").apply { mkdir() }
        val first = File(root, "first")
        val second = File(root, "second")
        val failure = runCatching {
            DecodedSongCache.prepareFile(dir, "a", first, null, 8) {
                first.writeBytes(ByteArray(4))
                error("interrupted")
            }
        }
        assertTrue(failure.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertFalse(DecodedSongCache.prepareFile(dir, "a", first, null, 8) { first.writeBytes(ByteArray(8)) })
        assertFalse(DecodedSongCache.prepareFile(dir, "b", second, null, 8) { second.writeBytes(ByteArray(8)) })
        assertEquals(8L, first.length())
        assertEquals("b-full.pcm", dir.listFiles()!!.single().name)
    }
}

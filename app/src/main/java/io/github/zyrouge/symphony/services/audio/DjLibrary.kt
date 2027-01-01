package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import io.github.zyrouge.symphony.services.database.store.DjTrackStore
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.zyrouge.symphony.services.ml.OrtBackendMode
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A completed row refers to a whole, immutable set of four synchronized stems. */
internal class DjLibrary(private val app: Context, private val store: DjTrackStore) {
    private companion object { val writer = Mutex() }
    private val root = File(app.noBackupFilesDir, "dj-library-v1")
    private fun paths(folder: File) = stemNames.map { File(folder, "$it.pcm") }

    private fun valid(track: DjTrack): Boolean {
        val folder = File(root, track.id)
        val ticks = (track.frames + DJ_RATE / TICKS - 1) / (DJ_RATE / TICKS)
        return File(folder, "levels").length() == ticks * 3 && paths(folder).all { it.length() == track.frames * 4 }
    }

    suspend fun list(): List<DjTrack> = writer.withLock {
        check(root.isDirectory || root.mkdirs()) { "Cannot create DJ library." }
        // Only the app-owned, retired model copy. Never touch the imported source.
        File(app.noBackupFilesDir, "UVR-MDX-NET-Inst_HQ_3.onnx").delete()
        val rows = store.all()
        val known = rows.mapTo(mutableSetOf()) { it.id }
        // Only remove abandoned work, never an in-progress separation.
        root.listFiles()?.filter { it.isDirectory && (it.name == "pending" ||
            (it.name.matches(Regex("[a-f0-9]{64}")) && it.name !in known)) }
            ?.forEach { it.deleteRecursively() }
        rows.filter(::valid)
    }

    fun open(track: DjTrack): Deck {
        check(valid(track)) { "Saved audio is missing. Choose the file again." }
        val folder = File(root, track.id)
        val analysis = DjAnalysis.read(File(folder, "levels"))
        val stems = paths(folder)
        val cache = File(folder, "bass-levels")
        val count = analysis.energy.size
        val bytes = if (cache.length() == count.toLong()) cache.readBytes() else {
            // Older library entries already have separated PCM. Only scan bass once.
            val hop = DJ_RATE / TICKS
            val block = java.nio.ByteBuffer.allocate(hop * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val levels = java.io.DataInputStream(stems[1].inputStream().buffered()).use { input ->
                FloatArray(count) { tick ->
                    val n = minOf(hop.toLong(), track.frames - tick.toLong() * hop).toInt() * 2
                    input.readFully(block.array(), 0, n * 2)
                    block.rewind()
                    var power = 0f
                    repeat(n) {
                        val sample = block.short / 32768f
                        power += sample * sample
                    }
                    kotlin.math.sqrt(power / n)
                }
            }
            val scale = maxOf(0.002f, levels.sortedArray()[(count * 0.98).toInt()])
            ByteArray(count) { (255 * levels[it] / scale).toInt().coerceAtMost(255).toByte() }
                .also { data -> runCatching { cache.writeBytes(data) } }
        }
        return Deck(track, analysis, stems, FloatArray(count) { (bytes[it].toInt() and 255) / 255f })
    }

    suspend fun remove(track: DjTrack) = writer.withLock {
        store.remove(track.id)
        File(root, track.id).deleteRecursively()
    }

    suspend fun prepare(uri: Uri, mode: OrtBackendMode, status: (String) -> Unit): DjTrack = writer.withLock {
        status("Checking library…")
        val key = checkNotNull(DecodedSongCache.fingerprint(app, uri)) { "Cannot read this song." }
        val existing = store.find(key)?.takeIf(::valid)
        if (existing != null) return@withLock existing
        val title = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Audio"
        val stage = File(root, "pending")
        stage.deleteRecursively()
        check(stage.mkdir()) { "Cannot allocate space for stems." }
        val files = HtdemucsFiles(stage)
        try {
            DecodedSongCache.prepare(app, uri, files.original, null, status, key)
            check(files.original.length() >= DJ_RATE * 4L * 3) { "Choose at least three seconds of audio." }
            val frames = StemSeparator.separate(app, files, mode, status)
            files.original.delete()
            status("Finding beats, key and vocal sections…")
            val (levels, musicalKey) = analyzeStems(files.stemFiles, frames)
            levels.save(File(stage, "levels"))
            val track = DjTrack(key, title, frames, levels.tempo(), musicalKey)
            files.stemFiles.zip(paths(stage)).forEach { (from, to) -> check(from.renameTo(to)) }
            currentCoroutineContext().ensureActive()
            val folder = File(root, key)
            if (folder.exists()) folder.deleteRecursively()
            check(stage.renameTo(folder)) { "Cannot save separated tracks." }
            store.save(track)
            // Once all four stems are stored the extra decoded copy is redundant.
            DecodedSongCache.discard(app, key)
            track
        } finally {
            stage.deleteRecursively()
        }
    }
}

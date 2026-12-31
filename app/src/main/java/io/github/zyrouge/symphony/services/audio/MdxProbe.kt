package io.github.zyrouge.symphony.services.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/** Shared verified model and CPU session setup for the two settings tests. */
internal object MdxProbe {
    const val FILE = "UVR-MDX-NET-Inst_HQ_3.onnx"
    private const val URL = "https://github.com/nomadkaraoke/python-audio-separator/releases/download/model-configs/$FILE"
    private const val SIZE = 66_759_214L
    private const val SHA256 = "317554b07fe1ea5279a77f2b1520a41ea4b93432560c4ffd08792c30fddf9adc"
    private const val ELEMENTS = MdxSpectrum.ELEMENTS
    private val shape = longArrayOf(1, 4, 3072, 256)
    private val client by lazy { OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build() }
    private val lock = Mutex()

    data class Timing(val loadMs: Long, val inferenceMs: Long)

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)
    fun installed(context: Context) = file(context).length() == SIZE

    // A previous screen's native run may still be finishing after navigation.
    suspend fun run(context: Context, uri: Uri?, status: (String) -> Unit): Timing = withSession(context, uri, status) { env, session, loadMs ->
        status("Loaded in $loadMs ms. Running one window…")
        val data = ByteBuffer.allocateDirect(ELEMENTS * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        // Reproducible, non-silent input in stereo real/imaginary spectrogram layout.
        repeat(ELEMENTS) { data.put(((it % 257) - 128) / 128f) }
        data.rewind()
        OnnxTensor.createTensor(env, data, shape).use { input ->
            val inputs = mapOf(session.inputNames.single() to input)
            val before = SystemClock.elapsedRealtime()
            session.run(inputs).use { outputs ->
                val inferenceMs = SystemClock.elapsedRealtime() - before
                status("Checking output…")
                val output = outputs[0] as OnnxTensor
                check(output.info.shape.contentEquals(shape)) { "Unexpected output shape." }
                val values = checkNotNull(output.floatBuffer) { "Expected FP32 output." }
                var nonzero = false
                while (values.hasRemaining()) {
                    val value = values.get()
                    check(value.isFinite()) { "Output contains NaN or infinity." }
                    if (value != 0f) nonzero = true
                }
                check(nonzero) { "The model returned only zeros." }
                Timing(loadMs, inferenceMs)
            }
        }
    }

    suspend fun separate(context: Context, song: Uri, files: MdxFiles, status: (String) -> Unit) {
        status("Decoding song…")
        decodeSong(context, song, files.original)
        withSession(context, null, status) { env, session, _ ->
            fun buffer() = ByteBuffer.allocateDirect(ELEMENTS * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            val input = buffer()
            val output = buffer()
            OnnxTensor.createTensor(env, input, shape).use { x ->
                OnnxTensor.createTensor(env, output, shape).use { y ->
                    val inputs = mapOf(session.inputNames.single() to x)
                    val outputs = mapOf(session.outputNames.single() to y)
                    separateWindows(files, input, output, status) {
                        session.run(inputs, outputs).close()
                    }
                }
            }
        }
    }

    private suspend fun <T> withSession(
        context: Context,
        uri: Uri?,
        status: (String) -> Unit,
        block: suspend (OrtEnvironment, OrtSession, Long) -> T,
    ): T = lock.withLock {
        val target = file(context)
        if (uri != null || !installed(context)) {
            val temp = File.createTempFile("mdx", ".part", context.noBackupFilesDir)
            try {
                if (uri != null) {
                    status("Importing model…")
                    val stream = checkNotNull(context.contentResolver.openInputStream(uri)) {
                        "Cannot open the selected file."
                    }
                    stream.use { copyVerified(it, temp, status) }
                } else {
                    status("Connecting to GitHub…")
                    client.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                        check(response.isSuccessful) { "Download failed (HTTP ${response.code}). Try importing the file." }
                        checkNotNull(response.body).byteStream().use { copyVerified(it, temp, status) }
                    }
                }
                currentCoroutineContext().ensureActive()
                check(temp.renameTo(target)) { "Could not save the model." }
            } finally {
                temp.delete()
            }
        }

        status("Loading FP32 model…")
        currentCoroutineContext().ensureActive()
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            val start = SystemClock.elapsedRealtime()
            env.createSession(target.absolutePath, options).use { session ->
                val loadMs = SystemClock.elapsedRealtime() - start
                currentCoroutineContext().ensureActive()
                block(env, session, loadMs)
            }
        }
    }

    private suspend fun copyVerified(input: InputStream, temp: File, status: (String) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        var percent = -1L
        temp.outputStream().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                check(bytes <= SIZE) { "Wrong file. Select $FILE." }
                digest.update(buffer, 0, count)
                out.write(buffer, 0, count)
                if (bytes * 100 / SIZE != percent) {
                    percent = bytes * 100 / SIZE
                    status("Saving model… $percent%")
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        check(bytes == SIZE && hash == SHA256) { "Incomplete or incorrect model. Select $FILE." }
    }
}

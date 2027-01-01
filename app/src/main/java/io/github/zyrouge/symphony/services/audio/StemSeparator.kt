package io.github.zyrouge.symphony.services.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.net.Uri
import io.github.zyrouge.symphony.services.ml.ManagedOrtSession
import io.github.zyrouge.symphony.services.ml.OrtAccelerator
import io.github.zyrouge.symphony.services.ml.OrtBackendMode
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

/** Verified HTDemucs 4-stem ONNX model (drums, bass, other, vocals) with accelerated sessions. */
internal object StemSeparator {
    // The current ONNX export fails QNN GPU layout conversion and HTP can
    // terminate the app inside createSession, before Kotlin can recover.
    val supportedModes = listOf(
        OrtBackendMode.AUTO, OrtBackendMode.NNAPI_FP16, OrtBackendMode.NNAPI_FP32,
        OrtBackendMode.XNNPACK, OrtBackendMode.CPU,
    )

    const val FILE = "htdemucs_fp16weights.onnx"
    private const val URL = "https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/main/$FILE"
    private const val SIZE = 165_612_636L
    private const val SHA256 = "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a"
    private val client by lazy { OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build() }
    private val lock = Mutex()

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)
    fun installed(context: Context) = file(context).length() == SIZE

    suspend fun importModel(context: Context, uri: Uri, status: (String) -> Unit) {
        lock.withLock { install(context, uri, status) }
    }

    suspend fun separate(
        context: Context,
        files: HtdemucsFiles,
        backendMode: OrtBackendMode,
        status: (String) -> Unit,
    ): Long {
        return withSession(context, backendMode, status) { env, managed ->
            fun buffer(elements: Int) = ByteBuffer.allocateDirect(elements * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            val input = buffer(HtdemucsSpec.INPUT_ELEMENTS)
            val output = buffer(HtdemucsSpec.OUTPUT_ELEMENTS)
            val inputName = managed.session.inputNames.firstOrNull { it == HtdemucsSpec.INPUT_NAME }
                ?: managed.session.inputNames.single()
            val outputName = managed.session.outputNames.firstOrNull { it == HtdemucsSpec.OUTPUT_NAME }
                ?: managed.session.outputNames.single()
            val backendLabel = managed.backend.label
            OnnxTensor.createTensor(env, input, HtdemucsSpec.INPUT_SHAPE).use { x ->
                OnnxTensor.createTensor(env, output, HtdemucsSpec.OUTPUT_SHAPE).use { y ->
                    val inputs = mapOf(inputName to x)
                    val outputs = mapOf(outputName to y)
                    separateHtdemucsChunks(
                        files = files,
                        input = input,
                        output = output,
                        status = { message -> status("$message · $backendLabel") },
                    ) {
                        managed.session.run(inputs, outputs).close()
                    }
                }
            }
        }
    }

    private suspend fun <T> withSession(
        context: Context,
        backendMode: OrtBackendMode,
        status: (String) -> Unit,
        block: suspend (OrtEnvironment, ManagedOrtSession) -> T,
    ): T = lock.withLock {
        require(backendMode in supportedModes) { "QNN is unavailable for this HTDemucs export." }
        install(context, null, status)
        val target = file(context)
        status("Preparing accelerator (${backendMode.shortLabel})…")
        currentCoroutineContext().ensureActive()
        val env = OrtEnvironment.getEnvironment()
        OrtAccelerator.createSession(
            env = env,
            modelPath = target.absolutePath,
            mode = backendMode,
            threads = OrtAccelerator.DEFAULT_THREADS,
            nativeLibraryDir = context.applicationInfo?.nativeLibraryDir,
            context = context,
            crashTag = "htdemucs",
            onStatus = status,
        ).use { managed ->
            currentCoroutineContext().ensureActive()
            block(env, managed)
        }
    }

    private suspend fun install(context: Context, uri: Uri?, status: (String) -> Unit) {
        val target = file(context)
        if (uri != null || !installed(context)) {
            val temp = File.createTempFile("htd", ".part", context.noBackupFilesDir)
            try {
                if (uri != null) {
                    status("Importing HTDemucs model…")
                    val stream = checkNotNull(context.contentResolver.openInputStream(uri)) {
                        "Cannot open the selected file."
                    }
                    stream.use { copyModel(it, temp, status) }
                } else {
                    status("Downloading HTDemucs (165.6 MB)…")
                    client.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                        check(response.isSuccessful) {
                            "Download failed (HTTP ${response.code}). Try importing $FILE."
                        }
                        checkNotNull(response.body).byteStream().use {
                            copyModel(it, temp, status)
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                check(temp.renameTo(target)) { "Could not save the model." }
            } finally {
                temp.delete()
            }
        }

    }

    private suspend fun copyModel(
        input: InputStream,
        temp: File,
        status: (String) -> Unit,
    ) {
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
                val p = bytes * 100 / SIZE
                if (p != percent) {
                    percent = p
                    status("Saving HTDemucs… $percent%")
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        check(bytes == SIZE && hash == SHA256) { "Incomplete or incorrect model. Expected $FILE." }
    }
}

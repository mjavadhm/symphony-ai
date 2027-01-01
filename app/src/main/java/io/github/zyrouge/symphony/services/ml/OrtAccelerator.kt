package io.github.zyrouge.symphony.services.ml

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.os.SystemClock
import android.system.Os
import java.io.File
import java.util.EnumSet
import kotlinx.coroutines.CancellationException

enum class OrtBackendMode(val shortLabel: String, val label: String) {
    AUTO("Auto", "Auto (NNAPI → XNNPACK → CPU)"),
    QNN_HTP_FP16("QNN FP16", "QNN HTP FP16 (NPU)"),
    QNN_HTP_FP32("QNN FP32", "QNN HTP FP32 (NPU)"),
    QNN_GPU("QNN GPU", "QNN Adreno GPU"),
    NNAPI_FP16("NNAPI FP16", "NNAPI FP16"),
    NNAPI_FP32("NNAPI FP32", "NNAPI FP32"),
    XNNPACK("XNNPACK", "XNNPACK (CPU)"),
    CPU("CPU", "CPU"),
}

enum class OrtBackend(val label: String, val isHardwareAccelerated: Boolean) {
    QNN_HTP_FP16("QNN HTP FP16 (NPU)", true),
    QNN_HTP_FP32("QNN HTP FP32 (NPU)", true),
    QNN_GPU("QNN Adreno GPU", true),
    NNAPI_FP16("NNAPI FP16", true),
    NNAPI_FP32("NNAPI FP32", true),
    XNNPACK("XNNPACK (CPU)", false),
    CPU("CPU", false),
}

class ManagedOrtSession(
    val session: OrtSession,
    val backend: OrtBackend,
    val loadMs: Long,
    val fallbackNotes: List<String> = emptyList(),
    private val onClosed: () -> Unit = {},
) : AutoCloseable {
    override fun close() {
        try {
            session.close()
        } finally {
            onClosed()
        }
    }
}

object OrtAccelerator {
    const val DEFAULT_THREADS = 4

    fun availableProviders(): Set<OrtProvider> = try {
        OrtEnvironment.getAvailableProviders()
    } catch (_: Throwable) {
        emptySet()
    }

    private fun crashMarker(context: Context, tag: String) =
        File(context.noBackupFilesDir, "ort_last_attempt_$tag.txt")

    fun consumeLastCrash(context: Context, tag: String): String? {
        val file = crashMarker(context, tag)
        if (!file.exists()) return null
        val text = runCatching { file.readText().trim() }.getOrNull()
        runCatching { file.delete() }
        return text?.takeIf { it.isNotBlank() }
    }

    fun clearCrashMarker(context: Context, tag: String) {
        runCatching { crashMarker(context, tag).delete() }
    }

    private fun writeCrashMarker(context: Context, tag: String, text: String) {
        runCatching { crashMarker(context, tag).writeText(text) }
    }

    fun createSession(
        env: OrtEnvironment,
        modelPath: String,
        mode: OrtBackendMode = OrtBackendMode.AUTO,
        threads: Int = DEFAULT_THREADS,
        nativeLibraryDir: String? = null,
        context: Context? = null,
        crashTag: String? = null,
        onStatus: (String) -> Unit = {},
    ): ManagedOrtSession {
        val providers = availableProviders()
        val candidates = resolveCandidates(
            mode = mode,
            hasQnn = OrtProvider.QNN in providers,
            hasNnapi = OrtProvider.NNAPI in providers,
            hasXnnpack = OrtProvider.XNNPACK in providers,
        )
        fun clearMarker() {
            if (context != null && crashTag != null) clearCrashMarker(context, crashTag)
        }
        fun mark(stage: String) {
            if (context != null && crashTag != null) writeCrashMarker(context, crashTag, stage)
        }
        // An ordinary ORT exception or cancellation is not a process crash. Keep the
        // marker only if Android actually terminates us during load, run or release.
        try {
            val (result, backend, fallbacks) = selectWithFallback(
                candidates = candidates,
                onTry = { candidate ->
                    onStatus("Loading model (${candidate.label})…")
                    mark("loading ${candidate.label}")
                },
            ) { candidate ->
                OrtSession.SessionOptions().use { options ->
                    configureSessionOptions(options, candidate, threads, nativeLibraryDir)
                    val start = SystemClock.elapsedRealtime()
                    val session = env.createSession(modelPath, options)
                    session to (SystemClock.elapsedRealtime() - start)
                }
            }
            mark("using ${backend.label}")
            return ManagedOrtSession(result.first, backend, result.second, fallbacks, ::clearMarker)
        } catch (error: Throwable) {
            clearMarker()
            throw error
        }
    }

    internal fun autoCandidates(): List<OrtBackendMode> {
        val providers = availableProviders()
        return resolveCandidates(
            OrtBackendMode.AUTO,
            OrtProvider.QNN in providers,
            OrtProvider.NNAPI in providers,
            OrtProvider.XNNPACK in providers,
        ).map { OrtBackendMode.valueOf(it.name) }
    }

    internal fun resolveCandidates(
        mode: OrtBackendMode,
        hasQnn: Boolean,
        hasNnapi: Boolean,
        hasXnnpack: Boolean,
    ): List<OrtBackend> = when (mode) {
        // Keep Auto safe from uncatchable native crashes in experimental QNN HTP compilation.
        // QNN FP16 / FP32 / GPU remain explicitly selectable for benchmarking.
        OrtBackendMode.AUTO -> buildList {
            if (hasNnapi) {
                add(OrtBackend.NNAPI_FP16)
                add(OrtBackend.NNAPI_FP32)
            }
            if (hasXnnpack) {
                add(OrtBackend.XNNPACK)
            }
            add(OrtBackend.CPU)
        }
        OrtBackendMode.QNN_HTP_FP16 -> {
            check(hasQnn) { "QNN is not available on this device/build." }
            listOf(OrtBackend.QNN_HTP_FP16)
        }
        OrtBackendMode.QNN_HTP_FP32 -> {
            check(hasQnn) { "QNN is not available on this device/build." }
            listOf(OrtBackend.QNN_HTP_FP32)
        }
        OrtBackendMode.QNN_GPU -> {
            check(hasQnn) { "QNN is not available on this device/build." }
            listOf(OrtBackend.QNN_GPU)
        }
        OrtBackendMode.NNAPI_FP16 -> {
            check(hasNnapi) { "NNAPI is not available on this device/build." }
            listOf(OrtBackend.NNAPI_FP16)
        }
        OrtBackendMode.NNAPI_FP32 -> {
            check(hasNnapi) { "NNAPI is not available on this device/build." }
            listOf(OrtBackend.NNAPI_FP32)
        }
        OrtBackendMode.XNNPACK -> {
            check(hasXnnpack) { "XNNPACK is not available on this device/build." }
            listOf(OrtBackend.XNNPACK)
        }
        OrtBackendMode.CPU -> listOf(OrtBackend.CPU)
    }

    internal fun <T> selectWithFallback(
        candidates: List<OrtBackend>,
        onTry: (OrtBackend) -> Unit = {},
        create: (OrtBackend) -> T,
    ): Triple<T, OrtBackend, List<String>> {
        require(candidates.isNotEmpty()) { "No ONNX Runtime backend candidates available." }
        val fallbacks = mutableListOf<String>()
        var lastError: Throwable? = null
        for (backend in candidates) {
            onTry(backend)
            try {
                return Triple(create(backend), backend, fallbacks.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                throw e
            } catch (e: Exception) {
                lastError = e
                fallbacks += "${backend.label}: ${e.message?.take(120) ?: e.javaClass.simpleName}"
            } catch (e: LinkageError) {
                lastError = e
                fallbacks += "${backend.label}: ${e.message?.take(120) ?: e.javaClass.simpleName}"
            }
        }
        throw lastError ?: IllegalStateException("Failed to initialize any ONNX Runtime backend.")
    }

    private fun resolveQnnLib(nativeLibraryDir: String?, fileName: String): String =
        nativeLibraryDir
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it, fileName) }
            ?.takeIf { it.exists() }
            ?.absolutePath
            ?: fileName

    private fun configureQnnHtp(
        options: OrtSession.SessionOptions,
        enableFp16: Boolean,
        threads: Int,
        nativeLibraryDir: String?,
    ) {
        // Keep BASIC_OPT so CPU-specific fusions do not prevent QNN HTP partitioning.
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        options.setIntraOpNumThreads(threads)
        if (!nativeLibraryDir.isNullOrBlank()) {
            try {
                val adspPath = "$nativeLibraryDir;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp"
                Os.setenv("ADSP_LIBRARY_PATH", adspPath, true)
            } catch (_: Throwable) {
                // Non-fatal: dynamic linker may still locate QNN stubs.
            }
        }
        options.addQnn(
            mapOf(
                "backend_path" to resolveQnnLib(nativeLibraryDir, "libQnnHtp.so"),
                "htp_performance_mode" to "burst",
                "enable_htp_fp16_precision" to if (enableFp16) "1" else "0",
            )
        )
    }

    private fun configureQnnGpu(
        options: OrtSession.SessionOptions,
        threads: Int,
        nativeLibraryDir: String?,
    ) {
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        options.setIntraOpNumThreads(threads)
        options.addQnn(
            mapOf(
                "backend_path" to resolveQnnLib(nativeLibraryDir, "libQnnGpu.so"),
            )
        )
    }

    private fun configureSessionOptions(
        options: OrtSession.SessionOptions,
        backend: OrtBackend,
        threads: Int,
        nativeLibraryDir: String?,
    ) {
        val safeThreads = threads.coerceAtLeast(1)
        when (backend) {
            OrtBackend.QNN_HTP_FP16 -> configureQnnHtp(options, enableFp16 = true, safeThreads, nativeLibraryDir)
            OrtBackend.QNN_HTP_FP32 -> configureQnnHtp(options, enableFp16 = false, safeThreads, nativeLibraryDir)
            OrtBackend.QNN_GPU -> configureQnnGpu(options, safeThreads, nativeLibraryDir)
            OrtBackend.NNAPI_FP16 -> {
                // Keep BASIC_OPT so CPU-only graph fusions do not break NNAPI partitioning.
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                options.setIntraOpNumThreads(safeThreads)
                options.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16, NNAPIFlags.CPU_DISABLED))
            }
            OrtBackend.NNAPI_FP32 -> {
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                options.setIntraOpNumThreads(safeThreads)
                options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
            }
            OrtBackend.XNNPACK -> {
                // Avoid thread contention between ORT's CPU pool and XNNPACK's internal pool.
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(1)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                options.addXnnpack(mapOf("intra_op_num_threads" to safeThreads.toString()))
            }
            OrtBackend.CPU -> {
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(safeThreads)
            }
        }
    }
}

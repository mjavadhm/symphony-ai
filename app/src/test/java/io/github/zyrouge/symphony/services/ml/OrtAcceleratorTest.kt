package io.github.zyrouge.symphony.services.ml

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OrtAcceleratorTest {
    @Test fun autoModeUsesSafeOrderWithoutExperimentalQnnHtp() {
        val candidates = OrtAccelerator.resolveCandidates(
            mode = OrtBackendMode.AUTO,
            hasQnn = true,
            hasNnapi = true,
            hasXnnpack = true,
        )
        assertEquals(
            listOf(
                OrtBackend.NNAPI_FP16,
                OrtBackend.NNAPI_FP32,
                OrtBackend.XNNPACK,
                OrtBackend.CPU,
            ),
            candidates,
        )
    }

    @Test fun autoModeSkipsUnavailableProviders() {
        assertEquals(
            listOf(OrtBackend.XNNPACK, OrtBackend.CPU),
            OrtAccelerator.resolveCandidates(
                OrtBackendMode.AUTO,
                hasQnn = true,
                hasNnapi = false,
                hasXnnpack = true,
            ),
        )
        assertEquals(
            listOf(OrtBackend.CPU),
            OrtAccelerator.resolveCandidates(
                OrtBackendMode.AUTO,
                hasQnn = false,
                hasNnapi = false,
                hasXnnpack = false,
            ),
        )
    }

    @Test fun explicitModeThrowsWhenUnavailable() {
        assertThrows(IllegalStateException::class.java) {
            OrtAccelerator.resolveCandidates(
                OrtBackendMode.QNN_HTP_FP16,
                hasQnn = false,
                hasNnapi = true,
                hasXnnpack = true,
            )
        }
        assertThrows(IllegalStateException::class.java) {
            OrtAccelerator.resolveCandidates(
                OrtBackendMode.QNN_GPU,
                hasQnn = false,
                hasNnapi = true,
                hasXnnpack = true,
            )
        }
        assertThrows(IllegalStateException::class.java) {
            OrtAccelerator.resolveCandidates(
                OrtBackendMode.XNNPACK,
                hasQnn = true,
                hasNnapi = true,
                hasXnnpack = false,
            )
        }
    }

    @Test fun selectWithFallbackRecordsFailuresAndSucceedsOnNextBackend() {
        val (value, backend, fallbacks) = OrtAccelerator.selectWithFallback(
            candidates = listOf(OrtBackend.NNAPI_FP16, OrtBackend.NNAPI_FP32, OrtBackend.XNNPACK),
        ) { candidate ->
            when (candidate) {
                OrtBackend.NNAPI_FP16 -> throw IllegalStateException("fp16 unsupported")
                OrtBackend.NNAPI_FP32 -> throw UnsatisfiedLinkError("missing symbol")
                else -> "ok"
            }
        }
        assertEquals("ok", value)
        assertEquals(OrtBackend.XNNPACK, backend)
        assertEquals(2, fallbacks.size)
        assertTrue(fallbacks[0].contains("fp16 unsupported"))
        assertTrue(fallbacks[1].contains("missing symbol"))
    }

    @Test fun selectWithFallbackRethrowsOutOfMemoryError() {
        assertThrows(OutOfMemoryError::class.java) {
            OrtAccelerator.selectWithFallback(
                candidates = listOf(OrtBackend.QNN_HTP_FP16, OrtBackend.CPU),
            ) {
                throw OutOfMemoryError("heap exhausted")
            }
        }
    }
}

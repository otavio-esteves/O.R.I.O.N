package network.orion.voice.service

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class OrionLocalRecognitionTest {
    @Test fun heavyWorkPurgesOnlyAfterUseAndBeforeReleasingTheSharedReservation() {
        for (nativeAvailable in listOf(true, false)) {
            val order = mutableListOf<String>()
            val lease = OrionVoiceWorkLease(java.io.Closeable { order.add("unlock") }) {
                order.add("purge")
                if (!nativeAvailable) throw UnsatisfiedLinkError()
            }
            order.add("unloaded")
            lease.close()
            lease.close()
            org.junit.Assert.assertEquals(listOf("unloaded", "purge", "unlock"), order)
        }
    }

    @Test fun decoderFailureDuringLoadingOrInferenceLeavesFallbackAvailable() {
        assertNull(optionalRecognition<String> { throw UnsatisfiedLinkError() })
        assertNull(optionalRecognition<String> { throw IllegalStateException() })
        assertEquals("fala", optionalRecognition { "fala" })
    }

    @Test fun cancellationAndProcessLevelFailuresPropagate() {
        assertThrows(CancellationException::class.java) { optionalRecognition<Unit> { throw CancellationException() } }
        assertThrows(OutOfMemoryError::class.java) { optionalRecognition<Unit> { throw OutOfMemoryError() } }
    }
}

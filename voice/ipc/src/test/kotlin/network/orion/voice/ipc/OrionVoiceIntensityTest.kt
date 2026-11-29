package network.orion.voice.ipc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionVoiceIntensityTest {
    private val id = "e2486433-128b-46a4-94fd-f25cc63e0abc"

    @Test fun capabilityRequiresSupportedVersionAndCanonicalSession() {
        assertTrue(OrionVoiceIntensity.supports(1,1,id))
        assertFalse(OrionVoiceIntensity.supports(2,1,id))
        assertFalse(OrionVoiceIntensity.supports(1,2,id))
        assertFalse(OrionVoiceIntensity.supports(1,1,id.uppercase()))
    }

    @Test fun onlyCurrentListeningSessionAcceptsQuantizedValuesAtTheNegotiatedRate() {
        val gate = OrionVoiceIntensityGate(id)
        assertFalse(gate.accepts(1,id,5,0))
        gate.listening(true)
        assertFalse(gate.accepts(2,id,5,0))
        assertFalse(gate.accepts(1,"outdated",5,0))
        assertFalse(gate.accepts(1,id,-1,0))
        assertFalse(gate.accepts(1,id,16,0))
        assertTrue(gate.accepts(1,id,15,0))
        assertFalse(gate.accepts(1,id,1,66))
        assertTrue(gate.accepts(1,id,0,67))
        gate.listening(false)
        assertFalse(gate.accepts(1,id,11,200))
    }
}

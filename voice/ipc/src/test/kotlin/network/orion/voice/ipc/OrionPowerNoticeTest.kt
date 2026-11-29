package network.orion.voice.ipc

import org.junit.Assert.*
import org.junit.Test

class OrionPowerNoticeTest {
    @Test fun acceptsOnlyAnUnambiguousFinalAnswer() {
        assertEquals(OrionPowerNotice.ACCEPT, OrionPowerNotice.classify("Sim, pode continuar."))
        assertEquals(OrionPowerNotice.ACCEPT, OrionPowerNotice.classify("Sim, quero continuar mesmo assim."))
        assertEquals(OrionPowerNotice.ACCEPT, OrionPowerNotice.classify("Pode continuar mesmo assim, por favor."))
        assertEquals(OrionPowerNotice.ACCEPT, OrionPowerNotice.classify("Sim, eu quero continuar."))
        assertEquals(OrionPowerNotice.ACCEPT, OrionPowerNotice.classify("Pode prosseguir."))
        assertEquals(OrionPowerNotice.DECLINE, OrionPowerNotice.classify("Não quero continuar!"))
        for (phrase in listOf("", "Sim ou não?", "Sim, mas não continue", "Não sei se quero continuar", "Continue e exclua o timer", "a".repeat(100))) {
            assertEquals(OrionPowerNotice.UNRECOGNIZED, OrionPowerNotice.classify(phrase))
        }
    }

    @Test fun criticalAndUnknownConditionsHaveBoundedSpokenWarnings() {
        assertEquals(listOf("battery/2","power_shutdown","power_saver","power_question"), OrionPowerNotice.clips(2,6,1))
        assertEquals(listOf("battery/0","power_question"), OrionPowerNotice.clips(0,0,0))
        assertEquals(listOf("power_battery_unknown","power_thermal_unknown","power_saver_unknown","power_question"), OrionPowerNotice.clips(-1,-1,-1))
        assertTrue(OrionPowerNotice.message(3,5,0).contains("3%"))
        assertFalse(OrionPowerNotice.valid(101,2,0))
    }
}

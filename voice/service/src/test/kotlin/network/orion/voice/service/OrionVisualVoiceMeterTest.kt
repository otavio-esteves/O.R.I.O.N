package network.orion.voice.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionVisualVoiceMeterTest {
    @Test fun levelsAreBoundedAndEmissionNeverCatchesUpInBursts() {
        val values = mutableListOf<Int>()
        val meter = OrionVisualVoiceMeter(values::add)
        val silence = ShortArray(160)
        val full = ShortArray(160) { if (it%2 == 0) Short.MIN_VALUE else Short.MAX_VALUE }
        for (now in 0L..1_000) meter.sample(silence,0,silence.size,now)
        assertEquals(14, values.size)
        assertTrue(values.all { it == 0 })
        meter.sample(full,0,full.size,1_050)
        meter.sample(full,0,full.size,1_117)
        assertEquals(15,values.last())
        val count = values.size
        repeat(10) { meter.sample(full,0,full.size,1_117) }
        assertEquals(count, values.size)
    }

    @Test fun integratesOnlyTheNewSamplesInEachRead() {
        val values = mutableListOf<Int>()
        val meter = OrionVisualVoiceMeter(values::add)
        val pcm = shortArrayOf(Short.MAX_VALUE,3277,-3277,0)
        meter.sample(pcm,1,1,20)
        meter.sample(pcm,2,1,67)
        assertEquals(listOf(7),values)
    }
}

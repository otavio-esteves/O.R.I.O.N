package network.orion.feature.home

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class OrionEventTimeTest {
    @Test fun repeatedLocalHourKeepsItsOffsetInTheActivityAndDiagnosticsViews() {
        val zone = ZoneId.of("America/New_York")
        assertEquals("01/11/2026 · 01:30:00 -04:00", formatOrionEventTime(Instant.parse("2026-11-01T05:30:00Z"), zone))
        assertEquals("01/11/2026 · 01:30:00 -05:00", formatOrionEventTime(Instant.parse("2026-11-01T06:30:00Z"), zone))
    }

    @Test fun eventsWithinTheSameSecondRemainDistinguishable() {
        val at = Instant.parse("2026-11-29T19:30:00.123456789Z")
        assertEquals("29/11/2026 · 16:30:00.123456789 -03:00", formatOrionEventTime(at, ZoneId.of("America/Sao_Paulo")))
    }
}

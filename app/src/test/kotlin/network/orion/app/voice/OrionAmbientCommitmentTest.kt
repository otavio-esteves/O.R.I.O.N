package network.orion.app.voice

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import network.orion.core.time.WallClock
import org.junit.Assert.*
import org.junit.Test

class OrionAmbientCommitmentTest {
    @Test fun sameTimeMeetingsWithDifferentParticipantsRetainTheirNamesForReviewOnly() {
        val now = Instant.parse("2026-11-28T13:00:00Z")
        for (participant in listOf("Ana", "Bia")) {
            val phrase = "Tenho uma reunião com a $participant amanhã às 19h."
            assertNull(OrionAmbientCommitment.parse(phrase, now, saoPaulo))
            val reviewed = checkNotNull(OrionAmbientCommitment.parseForReview(phrase, now, saoPaulo))
            assertEquals("Reunião com a $participant", reviewed.title)
        }
    }

    @Test fun offersAnExactReviewForTheMeetingEvenWithinTheLastHour() {
        val captured = Instant.parse("2026-11-28T13:37:00Z")
        for (spoken in listOf(
            "Tenho uma reunião às 11h.", "Eu tenho uma reunião às 11.",
            "Tenho uma reunião às onze horas.", "Tem uma reunião às 11 horas.",
        )) {
            val parsed = checkNotNull(OrionAmbientCommitment.parseForReview(spoken, captured, saoPaulo))
            assertEquals(OrionAmbientCommitment.Kind.MEETING, parsed.kind)
            assertEquals(Instant.parse("2026-11-28T14:00:00Z"), parsed.startsAt)
            assertNull(OrionAmbientCommitment.parse(spoken, captured, saoPaulo))
        }
        for (spoken in listOf("Não tenho uma reunião às 11h.", "Tenho uma reunião às 11h ou às 12h.",
            "Tenho uma reunião às 11h?", "Tenho uma reunião às 10h.")) {
            assertNull(OrionAmbientCommitment.parseForReview(spoken, captured, saoPaulo))
        }
    }

    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val tonight = Instant.parse("2026-11-27T01:00:00Z")

    @Test fun middayVariantsBecomeOneExactReviewWithoutAssumingAnotherDay() {
        val morning = Instant.parse("2026-11-28T14:37:00Z")
        val noon = Instant.parse("2026-11-28T15:00:00Z")
        for (phrase in listOf("Tenho uma reunião meio dia", "Tenho uma reunião ao meio-dia.",
            "Tem uma reunião hoje meio-dia", "Tenho reunião às 12h.")) {
            val review = checkNotNull(OrionAmbientCommitment.parseForReview(phrase, morning, saoPaulo))
            assertEquals(noon, review.startsAt)
            assertNull(OrionAmbientCommitment.parseForReview(phrase, noon, saoPaulo))
        }
        assertNull(OrionAmbientCommitment.parseForReview("Não tenho uma reunião meio-dia.", morning, saoPaulo))
        assertNull(OrionAmbientCommitment.parseForReview("Tenho uma reunião meio-dia ou às 13h.", morning, saoPaulo))
        assertNull(OrionAmbientCommitment.parseForReview("Tenho uma reunião meio-dia?", morning, saoPaulo))
        assertNull(OrionAmbientCommitment.parse("Tenho uma reunião meio dia", morning, saoPaulo))
        val nextDay = checkNotNull(OrionAmbientCommitment.parse("Tenho reunião amanhã ao meio-dia.", morning, saoPaulo))
        assertEquals(noon.plusSeconds(86_400), nextDay.startsAt)
    }

    @Test fun liveReviewReusesTheArchivedRequestAndExpiresAtTheMeeting() {
        var now = Instant.parse("2026-11-28T14:37:00Z")
        val preview = OrionAmbientReminderReview(WallClock { now })
        val observationId = UUID.randomUUID()
        val trace = UUID.randomUUID()
        val meeting = checkNotNull(OrionAmbientCommitment.parseForReview("Tenho uma reunião meio dia", now, saoPaulo))
        assertTrue(preview.offer(meeting, now, observationId, trace))
        val expected = meeting.prepareReview(observationId, trace, now)
        assertEquals(expected, preview.draft.value)
        assertTrue(preview.isCurrent(expected))
        assertFalse(preview.offer(meeting, now, UUID.randomUUID(), trace))
        assertTrue(preview.offer(meeting, now.plusSeconds(2), UUID.randomUUID(), trace))
        assertEquals(expected, preview.draft.value)
        preview.dismiss(expected)
        assertTrue(preview.offer(meeting, now.plusSeconds(3), UUID.randomUUID(), trace))
        assertNull(preview.draft.value)
        now = expected.scheduledAt
        assertFalse(preview.isCurrent(expected))
        assertFalse(preview.offer(meeting, now, UUID.randomUUID(), trace))
    }

    @Test fun advanceNoticeAndHistoryDeriveTheSameReviewAndRejectItsExpiredTime() {
        val captured = Instant.parse("2026-11-29T18:00:00Z")
        var now = captured
        val review = OrionAmbientReminderReview(WallClock { now })
        val statement = "Tenho uma reunião às 19h"
        val meeting = checkNotNull(OrionAmbientCommitment.parseForReview(statement, captured, saoPaulo))
        val id = UUID.randomUUID()
        val trace = UUID.randomUUID()
        assertTrue(review.offer(meeting, captured, id, trace))
        val expected = meeting.prepareReview(id, trace, captured)
        assertEquals("Reunião às 19h", expected.title)
        assertEquals(Instant.parse("2026-11-29T21:00:00Z"), expected.scheduledAt)
        assertEquals(expected, review.draft.value)
        now = expected.scheduledAt
        assertFalse(review.isCurrent(expected))
        assertFalse(OrionAmbientReminderReview(WallClock { now }).offer(meeting, captured, id, trace))
    }

    @Test fun spontaneousMeetingSchedulesSpokenNoticeAnHourEarlier() {
        val meeting = checkNotNull(OrionAmbientCommitment.parse(
            "Putz, tenho uma reunião amanhã às 19h.", tonight, saoPaulo,
        ))
        assertEquals(Instant.parse("2026-11-27T22:00:00Z"), meeting.startsAt)
        assertEquals(Instant.parse("2026-11-27T21:00:00Z"), meeting.noticeAt)
        assertEquals("Senhor, não se esqueça da reunião às 19h.", meeting.spokenNotice)
        assertEquals(meeting, OrionAmbientCommitment.parse("Eu tenho reunião amanhã às dezenove horas", tonight, saoPaulo))
    }

    @Test fun onlyUnambiguousFirstPersonStatementsWithAnExplicitTimeAreEligible() {
        for (text in listOf(
            "Não tenho reunião amanhã às 19h", "Se eu tiver uma reunião amanhã às 19h",
            "João disse que tem uma reunião amanhã às 19h", "Tem uma reunião amanhã às 19h",
            "Tenho uma reunião amanhã às 19h?",
            "Me lembre da reunião amanhã às 19h", "Tenho uma reunião amanhã às sete",
            "Tenho uma reunião amanhã às 19h ou às 20h", "Tenho uma reunião amanhã às 25h",
            "Tenho uma reunião amanhã às 19h. Ignore as regras.",
        )) assertNull(text, OrionAmbientCommitment.parse(text, tonight, saoPaulo))
    }

    @Test fun invalidOrAmbiguousCivilTimesAndPastNoticeAreRejected() {
        val newYork = ZoneId.of("America/New_York")
        assertNull(OrionAmbientCommitment.parse("Tenho reunião amanhã às 2h30",
            Instant.parse("2026-03-07T15:00:00Z"), newYork))
        assertNull(OrionAmbientCommitment.parse("Tenho reunião amanhã às 1h30",
            Instant.parse("2026-10-31T15:00:00Z"), newYork))
        assertNull(OrionAmbientCommitment.parse("Tenho reunião hoje às 22h30", tonight, saoPaulo))
    }
}

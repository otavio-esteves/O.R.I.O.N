package network.orion.app.voice

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import network.orion.core.commands.reminders.CreateReminder

internal sealed interface OrionCommitmentInterpretation {
    data class Ready(val commitment: OrionAmbientCommitment) : OrionCommitmentInterpretation
    data object Unrecognized : OrionCommitmentInterpretation

    class NeedsTime(
        val question: String,
        private val kind: OrionAmbientCommitment.Kind,
        private val title: String,
        private val date: LocalDate?,
        val zone: ZoneId,
        private val capturedAt: Instant,
        private val explicitRequest: Boolean,
        private val afterWork: Boolean,
        private val leadMinutes: Int?,
        private val morningChoice: LocalTime? = null,
        val heardClock: Boolean = false,
        private val clarifyPeriod: Boolean = false,
    ) : OrionCommitmentInterpretation {
        fun resolve(answer: String, answeredAt: Instant): OrionAmbientCommitment? =
            (interpretAnswer(answer, answeredAt) as? Ready)?.commitment

        val personalMeeting: Boolean get() = kind == OrionAmbientCommitment.Kind.MEETING && leadMinutes != null

        fun interpretAnswer(answer: String, answeredAt: Instant, spoken: Boolean = false): OrionCommitmentInterpretation {
            if (answeredAt < capturedAt) return Unrecognized
            val timeAnswer = OrionCommitmentGrammar.interactivePhrase(answer) ?: return Unrecognized
            val (phrase, specified) = if (leadMinutes != null) OrionCommitmentGrammar.splitLead(timeAnswer) else timeAnswer to null
            val minutes = specified ?: leadMinutes
            if (spoken && personalMeeting && morningChoice == null) {
                OrionCommitmentGrammar.spokenMeetingClockAnswer(phrase, date, capturedAt, zone, checkNotNull(minutes))?.let {
                    return if (it is Ready && it.commitment.startsAt <= answeredAt) Unrecognized else it
                }
            }
            val time = if (morningChoice != null) {
                OrionCommitmentGrammar.choosePeriod(phrase, morningChoice, spoken)
                    ?: return if (OrionCommitmentGrammar.parseAnswer(phrase, afterWork) == morningChoice) this else Unrecognized
            } else {
                val reading = OrionCommitmentGrammar.readClockAnswer(phrase, afterWork, spoken) ?: return Unrecognized
                if (clarifyPeriod && reading.needsPeriod) return NeedsTime(
                    OrionCommitmentGrammar.reminderPeriodQuestion(reading.time), kind, title, date, zone,
                    capturedAt, explicitRequest, afterWork, minutes, reading.time, heardClock = true, clarifyPeriod = true,
                )
                reading.time
            }
            if (date != null && zone.rules.getValidOffsets(date.atTime(time)).size != 1) {
                return NeedsTime(CLOCK_CHANGE_QUESTION, kind, title, date, zone, capturedAt, explicitRequest, afterWork, minutes,
                    heardClock = true, clarifyPeriod = clarifyPeriod)
            }
            return OrionAmbientCommitment.at(kind, title, date, time, zone, answeredAt, explicitRequest, minutes)
                ?.let(::Ready) ?: Unrecognized
        }

        /** A possible clock in an ambiguous final transcript is only a candidate for a new spoken question. */
        fun possibleGroceryTime(answer: String, answeredAt: Instant): OrionAmbientCommitment? {
            if (!afterWork || kind != OrionAmbientCommitment.Kind.GROCERIES || answeredAt < capturedAt) return null
            val time = OrionCommitmentGrammar.ambiguousDepartureTime(answer) ?: return null
            return OrionAmbientCommitment.at(kind, title, date, time, zone, answeredAt, explicitRequest, leadMinutes)
        }

        override fun toString() = "NeedsTime(<redacted>)"
        companion object {
            const val CLOCK_CHANGE_QUESTION = "Há uma mudança de horário nesse dia. Qual outro horário devo usar para o lembrete?"
        }
    }
}

/** A civil commitment in MAIN. Interpreting it only produces input for review. */
internal data class OrionAmbientCommitment(
    val kind: Kind,
    val startsAt: Instant,
    val zone: ZoneId,
    val title: String = kind.label,
    private val explicitRequest: Boolean = false,
    val interactiveLeadMinutes: Int? = null,
) {
    enum class Kind(val label: String, val spokenArticle: String, val advanceNotice: Boolean = true) {
        MEETING("Reunião", "da reunião"),
        APPOINTMENT("Compromisso", "do compromisso"),
        CONSULTATION("Consulta", "da consulta"),
        GROCERIES("Ir ao mercado", "de ir ao mercado", advanceNotice = false),
        BANK("Passar no banco", "de passar no banco", advanceNotice = false),
        BANK_RENT("Passar no banco para pagar o aluguel", "de passar no banco para pagar o aluguel", advanceNotice = false),
        PHARMACY("Passar na farmácia", "de passar na farmácia", advanceNotice = false),
        SCHOOL_PICKUP("Buscar na escola", "da saída da escola", advanceNotice = false),
    }

    val workdayErrand: Boolean get() = kind in workdayKinds && title == kind.label
    val noticeAt: Instant get() = if (kind.advanceNotice && !explicitRequest) startsAt.minus(Duration.ofHours(1)) else startsAt
    private val localTime: LocalTime get() = startsAt.atZone(zone).toLocalTime()
    private val displayTime: String get() = if (localTime.minute == 0) "${localTime.hour}h"
        else "${localTime.hour}h${localTime.minute.toString().padStart(2, '0')}"
    val spokenNotice: String get() = "Senhor, não se esqueça ${kind.spokenArticle} às $displayTime."
    val inferredTitle: String get() = "${kind.label} às $displayTime · Compromisso inferido"

    fun interactiveReminderAt(now: Instant): Instant {
        val preferred = interactiveLeadMinutes?.let { startsAt.minusSeconds(it * 60L) } ?: noticeAt
        return if (preferred > now) preferred else startsAt
    }

    fun interactiveReminderTitle(now: Instant): String =
        if (kind.advanceNotice && interactiveReminderAt(now) < startsAt) "$title às $displayTime" else title

    fun prepareReview(observationId: UUID, trace: UUID, capturedAt: Instant): CreateReminder {
        val id = UUID.nameUUIDFromBytes("orion_transcript_reminder/$observationId".toByteArray())
        return CreateReminder(id, interactiveReminderTitle(capturedAt), interactiveReminderAt(capturedAt), zone, id, trace)
    }

    override fun toString() = "OrionAmbientCommitment(<redacted>)"

    companion object {
        val workdayKinds = setOf(Kind.GROCERIES, Kind.BANK, Kind.BANK_RENT)
        fun parse(text: String, capturedAt: Instant, zone: ZoneId): OrionAmbientCommitment? =
            (OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.ATTRIBUTED)
                as? OrionCommitmentInterpretation.Ready)?.commitment?.takeIf { it.noticeAt > capturedAt }

        fun parseForReview(text: String, capturedAt: Instant, zone: ZoneId): OrionAmbientCommitment? =
            (OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.OBSERVATION)
                as? OrionCommitmentInterpretation.Ready)?.commitment

        /** workEndsAt, when supplied, must apply to the civil date of this request. */
        fun interpretForReview(text: String, capturedAt: Instant, zone: ZoneId, workEndsAt: LocalTime? = null,
            spoken: Boolean = false, clarifyPersonalAppointment: Boolean = false) =
            OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.INTERACTIVE,
                workEndsAt, spoken, clarifyPersonalAppointment)

        internal fun at(kind: Kind, title: String, date: LocalDate?, time: LocalTime, zone: ZoneId, now: Instant,
            explicitRequest: Boolean, interactiveLeadMinutes: Int? = null): OrionAmbientCommitment? {
            if (time.second != 0 || time.nano != 0) return null
            // Only a personal meeting in an active turn may omit its civil date (ADR-0019).
            val eventDate = date ?: now.atZone(zone).let { current ->
                if (time > current.toLocalTime()) current.toLocalDate() else current.toLocalDate().plusDays(1)
            }
            val local = eventDate.atTime(time)
            val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
            val whenDue = local.toInstant(offset)
            return if (whenDue > now) OrionAmbientCommitment(kind, whenDue, zone, title, explicitRequest, interactiveLeadMinutes) else null
        }
    }
}

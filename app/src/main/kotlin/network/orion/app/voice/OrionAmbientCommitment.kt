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
        private val date: LocalDate,
        private val zone: ZoneId,
        private val capturedAt: Instant,
        private val explicitRequest: Boolean,
        private val afterWork: Boolean,
    ) : OrionCommitmentInterpretation {
        fun resolve(answer: String, answeredAt: Instant): OrionAmbientCommitment? {
            if (answeredAt < capturedAt) return null
            val time = OrionCommitmentGrammar.parseAnswer(answer, afterWork) ?: return null
            return OrionAmbientCommitment.at(kind, title, date, time, zone, answeredAt, explicitRequest)
        }

        /** A possible clock in an ambiguous final transcript is only a candidate for a new spoken question. */
        fun possibleGroceryTime(answer: String, answeredAt: Instant): OrionAmbientCommitment? {
            if (!afterWork || kind != OrionAmbientCommitment.Kind.GROCERIES || answeredAt < capturedAt) return null
            val time = OrionCommitmentGrammar.ambiguousDepartureTime(answer) ?: return null
            return OrionAmbientCommitment.at(kind, title, date, time, zone, answeredAt, explicitRequest)
        }

        override fun toString() = "NeedsTime(<redacted>)"
    }
}

/** A civil commitment in MAIN. Interpreting it only produces input for review. */
internal data class OrionAmbientCommitment(
    val kind: Kind,
    val startsAt: Instant,
    val zone: ZoneId,
    val title: String = kind.label,
    private val explicitRequest: Boolean = false,
) {
    enum class Kind(val label: String, val spokenArticle: String, val advanceNotice: Boolean = true) {
        MEETING("Reunião", "da reunião"),
        APPOINTMENT("Compromisso", "do compromisso"),
        CONSULTATION("Consulta", "da consulta"),
        GROCERIES("Ir ao mercado", "de ir ao mercado", advanceNotice = false),
        PHARMACY("Passar na farmácia", "de passar na farmácia", advanceNotice = false),
        SCHOOL_PICKUP("Buscar na escola", "da saída da escola", advanceNotice = false),
    }

    val noticeAt: Instant get() = if (kind.advanceNotice && !explicitRequest) startsAt.minus(Duration.ofHours(1)) else startsAt
    private val localTime: LocalTime get() = startsAt.atZone(zone).toLocalTime()
    private val displayTime: String get() = if (localTime.minute == 0) "${localTime.hour}h"
        else "${localTime.hour}h${localTime.minute.toString().padStart(2, '0')}"
    val spokenNotice: String get() = "Senhor, não se esqueça ${kind.spokenArticle} às $displayTime."
    val inferredTitle: String get() = "${kind.label} às $displayTime · Compromisso inferido"

    fun interactiveReminderAt(now: Instant): Instant = if (noticeAt > now) noticeAt else startsAt

    fun interactiveReminderTitle(now: Instant): String =
        if (interactiveReminderAt(now) < startsAt) "$title às $displayTime" else title

    fun prepareReview(observationId: UUID, trace: UUID, capturedAt: Instant): CreateReminder {
        val id = UUID.nameUUIDFromBytes("orion_transcript_reminder/$observationId".toByteArray())
        return CreateReminder(id, interactiveReminderTitle(capturedAt), interactiveReminderAt(capturedAt), zone, id, trace)
    }

    override fun toString() = "OrionAmbientCommitment(<redacted>)"

    companion object {
        fun parse(text: String, capturedAt: Instant, zone: ZoneId): OrionAmbientCommitment? =
            (OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.ATTRIBUTED)
                as? OrionCommitmentInterpretation.Ready)?.commitment?.takeIf { it.noticeAt > capturedAt }

        fun parseForReview(text: String, capturedAt: Instant, zone: ZoneId): OrionAmbientCommitment? =
            (OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.OBSERVATION)
                as? OrionCommitmentInterpretation.Ready)?.commitment

        /** workEndsAt, when supplied, must apply to the civil date of this request. */
        fun interpretForReview(text: String, capturedAt: Instant, zone: ZoneId, workEndsAt: LocalTime? = null) =
            OrionCommitmentGrammar.interpret(text, capturedAt, zone, OrionCommitmentGrammar.Source.INTERACTIVE, workEndsAt)

        internal fun at(kind: Kind, title: String, date: LocalDate, time: LocalTime, zone: ZoneId, now: Instant,
            explicitRequest: Boolean): OrionAmbientCommitment? {
            if (time.second != 0 || time.nano != 0) return null
            val local = date.atTime(time)
            val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
            val whenDue = local.toInstant(offset)
            return if (whenDue > now) OrionAmbientCommitment(kind, whenDue, zone, title, explicitRequest) else null
        }
    }
}

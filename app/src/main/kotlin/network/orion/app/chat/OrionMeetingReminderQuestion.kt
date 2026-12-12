package network.orion.app.chat

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CancellationException
import network.orion.app.reminderdelivery.OrionForegroundNotice
import network.orion.app.voice.OrionAmbientCommitment
import network.orion.app.voice.OrionCommitmentGrammar
import network.orion.app.voice.OrionCommitmentInterpretation
import network.orion.core.orchestrator.chat.OrionChatInputPolicy
import network.orion.core.queries.reminders.ReminderAlertState
import network.orion.core.queries.reminders.ReminderContentState
import network.orion.core.queries.reminders.ReminderState
import network.orion.core.queries.reminders.ReminderSummary

/** A question identifies an existing automatic notice. It never goes through command preparation. */
internal class OrionMeetingReminderQuestion private constructor(private val notice: OrionForegroundNotice?) {
    suspend fun answer(find: (suspend (UUID) -> ReminderSummary?)?): String {
        val target = notice ?: return "Para consultar o aviso, indique a data e o horário da reunião. Por exemplo, “Tenho reunião amanhã às 16:30?”"
        if (find == null) return unavailable
        val row = try {
            find(target.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            return unavailable
        }
        val format = dateTime.withZone(target.zone)
        val event = "a reunião de ${format.format(target.eventAt)}"
        if (row == null) return "Não encontrei um aviso automático em Lembretes para $event."
        if (row.reminderId != target.id || row.contentState != ReminderContentState.READABLE ||
            row.zoneId != target.zone.id || row.title != target.title) return unavailable
        if (row.state == ReminderState.CANCELLED) return "O aviso automático para $event foi cancelado."
        return when (row.alertState) {
            ReminderAlertState.AWAITING_SCHEDULE, ReminderAlertState.SCHEDULED ->
                "Há um aviso automático em Lembretes para $event. O horário do aviso é ${format.format(row.scheduledAt)}."
            ReminderAlertState.DELIVERED -> "O aviso automático para $event já foi entregue."
            ReminderAlertState.UNCERTAIN -> "Existe um aviso automático para $event. A entrega está sem confirmação."
            ReminderAlertState.DISABLED, ReminderAlertState.EXPIRED -> "O aviso automático para $event está inativo."
        }
    }

    companion object {
        private const val unavailable = "Não consegui consultar esse aviso em Lembretes agora."
        private val dateTime = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
        private val personalMeeting = Regex("""^(?:eu +)?tenho +(?:uma +)?reuni[ãa]o\b""", RegexOption.IGNORE_CASE)

        fun parse(text: String, now: Instant, zone: ZoneId): OrionMeetingReminderQuestion? {
            if (OrionChatInputPolicy.validate(text) != null) return null
            val phrase = text.trimEnd()
            if (!phrase.endsWith('?')) return null
            val stated = OrionCommitmentGrammar.interactivePhrase(phrase.dropLast(1)) ?: return null
            if ('?' in stated || !personalMeeting.containsMatchIn(stated)) return null
            return when (val result = OrionAmbientCommitment.interpretForReview(stated, now, zone)) {
                is OrionCommitmentInterpretation.Ready -> {
                    val meeting = result.commitment
                    val minutes = meeting.interactiveLeadMinutes ?: return null
                    if (meeting.kind != OrionAmbientCommitment.Kind.MEETING || meeting.title != meeting.kind.label) return null
                    OrionMeetingReminderQuestion(OrionForegroundNotice(meeting.startsAt, zone, minutes, meeting.kind))
                }
                is OrionCommitmentInterpretation.NeedsTime -> OrionMeetingReminderQuestion(null)
                OrionCommitmentInterpretation.Unrecognized -> null
            }
        }
    }
}

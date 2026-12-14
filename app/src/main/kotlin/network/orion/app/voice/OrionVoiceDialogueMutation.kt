package network.orion.app.voice

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import network.orion.app.chat.OrionWrittenDraft
import network.orion.app.reminderdelivery.OrionDialogueNotice
import network.orion.app.reminderdelivery.OrionForegroundNotice
import network.orion.app.reminderdelivery.OrionRequestedReminderNotice

internal class OrionVoiceDialogueHandoff(val message: String, val afterCommit: (() -> String)? = null)

/** Version 1 carries only the resolved command. The transcript and follow-up context stay in the live turn. */
internal sealed class OrionVoiceDialogueMutation(val lifetimeMillis: Long) {
    class Creation(val draft: OrionWrittenDraft.Creation) : OrionVoiceDialogueMutation(30_000)
    class Reminder(val notice: OrionDialogueNotice) : OrionVoiceDialogueMutation(90_000)

    fun write(out: DataOutputStream) {
        when (this) {
            is Creation -> when (val creation = draft) {
                is OrionWrittenDraft.Task -> {
                    out.writeUTF("task")
                    out.writeUTF(creation.title)
                }
                is OrionWrittenDraft.Timer -> {
                    out.writeUTF("timer")
                    out.writeUTF(creation.title)
                    out.writeLong(creation.seconds)
                }
            }
            is Reminder -> {
                out.writeUTF(if (notice is OrionRequestedReminderNotice) "requested_reminder" else "foreground_reminder")
                out.writeUTF(notice.fields)
            }
        }
    }

    companion object {
        fun read(input: DataInputStream, requestId: UUID): OrionVoiceDialogueMutation? =
            when (input.readUTF()) {
                "task" -> Creation(OrionWrittenDraft.Task(input.readUTF()))
                "timer" -> Creation(OrionWrittenDraft.Timer(input.readUTF(), input.readLong()))
                "requested_reminder" -> OrionRequestedReminderNotice.read(input.readUTF())
                    ?.takeIf { it.id == requestId }?.let(::Reminder)
                "foreground_reminder" -> OrionForegroundNotice.read(input.readUTF())?.let(::Reminder)
                else -> null
            }
    }
}

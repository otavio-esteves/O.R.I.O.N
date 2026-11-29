package network.orion.voice.ipc

/** Protocol 1.0. Only the opaque id and the ephemeral ticket cross the system service. */
object OrionReminderSpeechProtocol {
    const val MAJOR = 1
    const val MINOR = 0
    const val MAJOR_KEY = "orion_reminder_speech_major"
    const val MINOR_KEY = "orion_reminder_speech_minor"
    fun compatible(major: Int, minor: Int) = major == MAJOR && minor >= MINOR
    const val ID_KEY = "orion_reminder_action_id"
    const val TICKET_KEY = "orion_reminder_speech_ticket"
    const val MAX_TEXT = 1200
    const val SPOKEN = 1
    const val NOT_INVOKED = 2
    const val UNKNOWN = 3
}

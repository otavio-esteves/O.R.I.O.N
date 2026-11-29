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
    // Includes cold starts of both the voice process and the installed TTS engine.
    // The complete exchange must still finish within the two-minute execution lease.
    const val START_TIMEOUT_MS = 15_000L
    const val PLAYBACK_TIMEOUT_MS = 100_000L
    const val RESULT_TIMEOUT_MS = START_TIMEOUT_MS + PLAYBACK_TIMEOUT_MS + 1_000L
    const val SPOKEN = 1
    const val NOT_INVOKED = 2
    const val UNKNOWN = 3
}

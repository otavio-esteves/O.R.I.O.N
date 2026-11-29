package network.orion.voice.service

enum class OrionAmbientListeningState {
    DISCLOSURE_REQUIRED,
    PAUSED,
    MICROPHONE_PERMISSION_REQUIRED,
    ASSISTANT_REQUIRED,
    WAITING,
    CAPTURING,
    SILENCED,
    INTERACTIVE_VOICE,
}

internal enum class OrionAmbientConsent(val record: String) {
    UNKNOWN(""),
    ALLOWED("1:allowed"),
    PAUSED("1:paused");

    fun restriction(unlocked: Boolean, permission: Boolean, assistant: Boolean) = when {
        !unlocked -> OrionAmbientListeningState.WAITING
        this == UNKNOWN -> OrionAmbientListeningState.DISCLOSURE_REQUIRED
        this == PAUSED -> OrionAmbientListeningState.PAUSED
        !permission -> OrionAmbientListeningState.MICROPHONE_PERMISSION_REQUIRED
        !assistant -> OrionAmbientListeningState.ASSISTANT_REQUIRED
        else -> null
    }

    companion object {
        fun read(record: String?) = when (record) {
            ALLOWED.record -> ALLOWED
            PAUSED.record -> PAUSED
            else -> UNKNOWN
        }
    }
}

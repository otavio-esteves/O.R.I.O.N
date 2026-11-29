package network.orion.core.resources

/** Unknown energy readings are an explicit warning for an interactive request. */
data class OrionInteractivePower(val battery: Int?, val thermal: Int?, val powerSave: Boolean?) {
    val needsConsent: Boolean get() = battery !in 21..100 || thermal !in 0..1 || powerSave != false
}

enum class OrionPowerChoice { NO_WARNING, USER_CONFIRMED }

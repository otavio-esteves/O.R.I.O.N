package network.orion.voice.service

private val markup = Regex("[*`_#]+")
private val whitespace = Regex("\\s+")
private val bullet = Regex("^[-•]\\s+")
private val paragraphBreak = Regex("""(?:\r?\n[ \t]*){2,}|\r?\n[ \t]*[-•*][ \t]+""")
private val dottedName = Regex("""(?i)(?<![\p{L}\d])O\.R\.I\.O\.N\.(?![\p{L}\d])""")
private val clock = Regex("""(?<![\p{L}\d:])(\d{1,2})(?::(\d{2})|h(\d{2})?)(?![\p{L}\d:])""")
private val clockPrefix = Regex("""(?<![\p{L}\p{M}\d])(?:às|à|das|pelas|são|para as)\s*$""", RegexOption.IGNORE_CASE)
private val clockPeriod = Regex("""^\s+da (?:manhã|tarde|noite|madrugada)(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
private val hourNames = listOf("zero", "uma", "duas", "três", "quatro", "cinco", "seis",
    "sete", "oito", "nove", "dez", "onze", "doze")

private val minuteNames = mapOf(5 to "cinco", 10 to "dez", 15 to "quinze", 20 to "vinte",
    25 to "vinte e cinco", 35 to "trinta e cinco", 40 to "quarenta", 45 to "quarenta e cinco",
    50 to "cinquenta", 55 to "cinquenta e cinco")

/** Preserve sentence boundaries and expand written times before local speech synthesis. */
internal fun orionSpokenText(text: String): String = text.split(paragraphBreak).map { paragraph ->
    val cleaned = paragraph.replace(dottedName, "Órion").replace(markup, "").trim()
        .replaceFirst(bullet, "").replace(whitespace, " ")
    clock.replace(cleaned) { match ->
        val hour = match.groupValues[1].toInt()
        val minute = (match.groupValues[2] + match.groupValues[3]).ifEmpty { "0" }.toInt()
        if (hour == 24 && minute == 0) return@replace "24 horas"
        if (hour !in 0..23 || minute !in 0..59) return@replace match.value
        val explicitPeriod = clockPeriod.containsMatchIn(cleaned.substring(match.range.last + 1))
        val civilTime = explicitPeriod || ':' in match.value || clockPrefix.containsMatchIn(cleaned.take(match.range.first))
        val hours = when (hour) { 1 -> "uma hora"; 2 -> "duas horas"; else -> "$hour horas" }
        when {
            minute == 0 -> hours
            minute == 30 && civilTime && hour in 1..12 -> "${hourNames[hour]} e meia"
            minute == 30 && civilTime && hour in 13..23 -> {
                val period = if (hour < 19) "da tarde" else "da noite"
                val spoken = "${hourNames[hour - 12]} e meia"
                if (explicitPeriod) spoken else "$spoken $period"
            }
            civilTime && hour in 1..23 && hour != 12 && minute in minuteNames -> {
                val period = when (hour) {
                    in 1..5 -> "da madrugada"
                    in 6..11 -> "da manhã"
                    in 13..18 -> "da tarde"
                    else -> "da noite"
                }
                val spoken = "${hourNames[if (hour > 12) hour - 12 else hour]} e ${minuteNames.getValue(minute)}"
                if (explicitPeriod) spoken else "$spoken $period"
            }
            minute == 30 && !civilTime -> "$hours e meia"
            minute == 1 -> "$hours e um minuto"
            else -> "$hours e $minute minutos"
        }
    }
}.filter { it.any(Char::isLetterOrDigit) }.joinToString(" ") { phrase ->
    if (phrase.last() in ".!?:;…") phrase else "$phrase."
}

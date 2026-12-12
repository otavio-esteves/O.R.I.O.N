package network.orion.core.orchestrator.chat

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import network.orion.core.model.OrionMemoryOrigin
import network.orion.core.orchestrator.routing.withoutConversationalOpening

private val numberWords = buildMap {
    val small = listOf("zero", "um", "dois", "três", "quatro", "cinco", "seis", "sete", "oito", "nove",
        "dez", "onze", "doze", "treze", "catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove")
    small.forEachIndexed { index, word -> put(word, index.toString()) }
    put("uma", "1")
    put("duas", "2")
    put("tres", "3")
    put("quatorze", "14")
    put("cem", "100")
}
private val tensWords = listOf("vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")
private val digits = Regex("""-?[0-9]+(?:[.,][0-9]+)?""")
private const val operand = """(-?[0-9]+(?:[.,][0-9]+)?|\p{L}+(?: e \p{L}+)?)"""
private val expression = Regex("""(?:quanto (?:é|dá|que é) )?$operand(?: (mais|menos|vezes|multiplicado por|dividido por) | *([+*/×÷−-]) *)$operand""")
private val spaces = Regex(" +")

private fun numeral(words: String): String? {
    if (digits.matches(words)) return words
    numberWords[words]?.let { return it }
    val tens = tensWords.indexOf(words.substringBefore(" e "))
    if (tens < 0) return null
    val onesWord = words.substringAfter(" e ", "")
    val ones = if (onesWord.isEmpty()) "0" else numberWords[onesWord] ?: return null
    if (ones.length != 1 || (ones == "0" && onesWord.isNotEmpty())) return null
    return "${tens + 2}$ones"
}

/** Render a complete Portuguese arithmetic utterance in the same notation as a typed question.
 * The original transcript stays visible. This representation is also used to detect a model echo.
 */
internal fun explicitCalculationQuestion(request: String): String? =
    parseExpression(request)?.let { (left, op, right) -> "Quanto é $left $op $right?" }

private fun parseExpression(request: String): Triple<String, String, String>? {
    if (request.length !in 3..160) return null
    val phrase = request.trim().trimEnd('.', '?', '!').trimEnd().lowercase().replace(spaces, " ")
    val match = expression.matchEntire(phrase) ?: return null
    val (first, spoken, symbol, second) = match.destructured
    val left = numeral(first) ?: return null
    val right = numeral(second) ?: return null
    val operation = when (spoken.ifEmpty { symbol }) {
        "mais", "+" -> "+"
        "menos", "-", "−" -> "-"
        "vezes", "multiplicado por", "×", "*" -> "*"
        "dividido por", "÷", "/" -> "/"
        else -> return null
    }
    return Triple(left, operation, right)
}

private val continuation = Regex("""e (mais|menos|vezes|dividido por) $operand[?!.]?""", RegexOption.IGNORE_CASE)

/** Recompute from the user's operands. A model reply or an unrelated numeral is not an accumulator. */
internal fun calculationAnswer(text: String, history: List<OrionChatTurn>): String? {
    if (text.length > 160) return null
    val next = continuation.matchEntire(text)
    val expression = if (next == null) parseExpression(text) else {
        val reply = history.lastOrNull() ?: return null
        val request = history.getOrNull(history.lastIndex - 1) ?: return null
        if (reply.user || reply.origin != OrionMemoryOrigin.SYSTEM_DERIVED || !request.user ||
            request.origin != OrionMemoryOrigin.USER_DECLARED || !digits.matches(reply.text) ||
            listOf(request, reply).any { it.usedSelectedMemory || it.proposal != null || it.archiveId != null }) return null
        val prior = withoutConversationalOpening(request.text).trimEnd()
        if (calculationAnswer(prior, history.dropLast(2)) != reply.text) return null
        parseExpression(reply.text + " " + text.drop(2))
    } ?: return null
    val (left, op, right) = expression
    val x = left.replace(',', '.').toBigDecimal()
    val y = right.replace(',', '.').toBigDecimal()
    val value = when (op) {
        "+" -> x + y
        "-" -> x - y
        "*" -> x * y
        else -> {
            if (y.signum() == 0) return "Não é possível dividir por zero."
            try { x.divide(y) } catch (_: ArithmeticException) {
                val rounded = x.divide(y, java.math.MathContext(12, RoundingMode.HALF_UP))
                return "Aproximadamente " + display(rounded)
            }
        }
    }
    return display(value)
}

private fun display(number: BigDecimal) = number.stripTrailingZeros().toPlainString().replace('.', ',')

// Only explicit civil arithmetic without dates, zones, or scheduling effects.
private const val time = """([01]?\d|2[0-3])(?:h([0-5]\d)?|:([0-5]\d))"""
private val elapsed = Regex("""(?:sa[ií]|parti) [àa]s? $time e cheguei [àa]s? $time[.,]? (?:quantos minutos (?:levei|demorei)|quanto tempo (?:levei|demorei))\??""", RegexOption.IGNORE_CASE)
private val endTime = Regex("""(?:se )?(?:[oa] [\p{L}]+ )?come[çc]a [àa]s? $time e dura $operand (minutos?|horas?)[.,]? (?:quando|que horas|a que horas) (?:termina|acaba)\??""", RegexOption.IGNORE_CASE)
private val civil = DateTimeFormatter.ofPattern("HH:mm")

internal fun clockAnswer(text: String): String? {
    if (text.length !in 12..240) return null
    fun MatchResult.minuteOfDay(i: Int): Int = groupValues[i].toInt() * 60 +
        (groupValues[i + 1] + groupValues[i + 2]).ifEmpty { "0" }.toInt()
    elapsed.matchEntire(text)?.let {
        val minutes = it.minuteOfDay(4) - it.minuteOfDay(1)
        if (minutes < 0) return "Se a chegada foi no dia seguinte, foram " + (1440 + minutes) + " minutos."
        return if (minutes == 1) "1 minuto" else "$minutes minutos"
    }
    val at = endTime.matchEntire(text) ?: return null
    val amount = numeral(at.groupValues[4].lowercase())?.toIntOrNull()?.takeIf { it in 1..1440 } ?: return null
    val duration = if (at.groupValues[5].startsWith("h", true)) amount * 60 else amount
    if (duration > 1440) return null
    val end = at.minuteOfDay(1) + duration
    return LocalTime.ofSecondOfDay(end % 1440 * 60L).format(civil) + if (end >= 1440) " do dia seguinte" else ""
}

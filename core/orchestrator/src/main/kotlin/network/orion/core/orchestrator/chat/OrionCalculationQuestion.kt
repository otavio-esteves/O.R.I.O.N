package network.orion.core.orchestrator.chat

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
 * The original transcript stays visible. The model still supplies the answer.
 */
internal fun explicitCalculationQuestion(request: String): String? {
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
    return "Quanto é $left $operation $right?"
}

package network.orion.core.orchestrator.chat

import java.util.Locale

/** A conversational turn has no receipt identifying which action the speaker means. */
object OrionActionStatusQuestion {
    private const val ADDRESS = "(?:(?:[oó]rion[, ]+)?(?:voc[êe] )?(?:j[áa] )?)"
    private const val ARTICLE = "(?:(?:o |a )?(?:meu|minha|seu|sua|esse|essa|este|esta|aquele|aquela) |o |a |um |uma )?"
    private const val ITEM = "(lembrete|tarefa|alarme)"
    private const val DETAIL = "(?: (?:de|da|do|sobre|para|pra) [^.!?\"“”]+)?"
    private val recorded = Regex(ADDRESS + "(?:criou|salvou|agendou|programou|registrou|adicionou|" +
        "(?:acabou de|conseguiu) (?:criar|salvar|agendar|programar|registrar|adicionar)) " + ARTICLE + ITEM + DETAIL)
    private val recordedPassive = Regex(ARTICLE + ITEM + " (?:j[áa] )?foi (?:criad[oa]|salv[oa]|agendad[oa]|programad[oa]|registrad[oa])")
    private val payment = Regex(ADDRESS + "(?:(?:efetuou|fez|realizou) " + ARTICLE + "pagamento|pagou " +
        ARTICLE + "(?:boleto|conta|fatura))" + DETAIL)
    private val formatRequest = Regex("responda (?:apenas|s[oó]) (?:com )?sim ou n[ãa]o\\.?")

    fun reply(text: String): String? {
        val normalized = text.trim().lowercase(Locale.ROOT)
        val afterQuestion = normalized.substringAfter('?', "").trim()
        if (afterQuestion.isNotEmpty() && !formatRequest.matches(afterQuestion)) return null
        val question = normalized.substringBefore('?').trimEnd('.', ' ')
        val item = (recorded.matchEntire(question) ?: recordedPassive.matchEntire(question))?.groupValues?.get(1)
        return when (item) {
            "lembrete" -> "Não tenho uma confirmação desse lembrete aqui. Confira na tela Lembretes."
            "tarefa" -> "Não tenho uma confirmação dessa tarefa aqui. Confira na tela Tarefas."
            "alarme" -> "Não tenho uma confirmação desse alarme aqui. Confira onde você costuma programar seus alarmes."
            else -> if (payment.matches(question)) "Não tenho acesso a um comprovante desse pagamento. Confira o histórico no seu banco." else null
        }
    }
}

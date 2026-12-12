package network.orion.app.voice

import java.util.Locale
import network.orion.core.orchestrator.chat.OrionChatTurn

private val spokenWord = Regex("""\p{L}+""")

private const val presenceWords = """(?:voc[eê] )?(?:est[áa]|t[áa]) por a[íi]"""
private val presenceQuestion = Regex("""(?:(?:fala|oi) )?[oó]rion $presenceWords|$presenceWords [oó]rion""")

/** A final interactive utterance may address the assistant, answer it or be an unfinished fragment. */
internal fun interactiveVoiceAddressReply(text: String, history: List<OrionChatTurn>): String? {
    val raw = text.trim()
    val phrase = raw.trimEnd('.', '!', '?', ',', '…').trimEnd().lowercase(Locale.ROOT)
    val normalized = spokenWord.findAll(phrase).joinToString(" ") { it.value }
    if (presenceQuestion.matches(normalized)) return "Estou aqui."
    when (phrase) {
        "orion", "órion", "o.r.i.o.n", "oi, orion", "oi, órion", "oi orion", "oi órion" -> return "Estou aqui."
        "oi", "olá" -> return "Olá!"
        "hum", "hmm", "ahn", "hã" -> return "Estou ouvindo. Pode continuar."
        "ajuda", "socorro", "continue", "repita", "explique", "resuma", "obrigado", "obrigada", "valeu", "tchau" -> return null
    }
    if ('?' in raw || !spokenWord.matches(phrase)) return null
    val last = history.lastOrNull()
    if (last != null && !last.user && last.text.trimEnd().endsWith('?')) return null
    if (history.takeLast(2).any { turn -> spokenWord.findAll(turn.text).any { it.value.equals(phrase, ignoreCase = true) } })
        return null
    return when (phrase) {
        "ariel" -> "Ouvi “Ariel”. Você quis chamar o Orion ou falar sobre Ariel?"
        "oriental" -> "Ouvi “oriental”. Você quis me chamar ou quer saber algo sobre essa palavra?"
        else -> "Pode completar a pergunta?"
    }
}

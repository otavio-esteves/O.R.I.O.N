package network.orion.core.orchestrator.chat

import java.text.Normalizer
import java.util.Locale
import network.orion.core.model.OrionMemoryOrigin
import network.orion.core.orchestrator.routing.withoutConversationalOpening

/** Read-only interpretation of a validated interactive turn. No result is routed as a command. */
object OrionConversation {
    fun localAnswer(request: String, history: List<OrionChatTurn>): String? {
        if (OrionChatInputPolicy.validate(request) != null) return null
        val phrase = withoutConversationalOpening(request).trimEnd()
        if (hypotheticalConfirmation.matches(phrase)) {
            return "Não dá para confirmar só com essa informação. Você descreveu uma possibilidade."
        }
        return OrionActionStatusQuestion.reply(phrase) ?: calculationAnswer(phrase, history.takeLast(20)) ?: clockAnswer(phrase)
    }

    // Only the epistemic question about a single stated possibility. A condition can still
    // have a definite consequence, so leave questions about that consequence to the model.
    private val hypotheticalConfirmation = Regex(
        """(?:talvez|pode ser que|[ée] poss[íi]vel que|se) [^.!?;"]{1,180}\. +""" +
            """(?:(?:isso|isto|[ao] \p{L}+) (?:est[áa]|[ée]) (?:confirmad[ao]|garantid[ao]|cert[ao])|""" +
            """(?:isso|isto) garante que [^.!?;"]{1,80})\?""", RegexOption.IGNORE_CASE,
    )
    private val accents = Regex("\\p{M}+")
    private val word = Regex("[\\p{L}\\p{N}]+")
    private val ignored = setOf("como", "qual", "quais", "quando", "onde", "voce", "quem", "sobre", "meu",
        "minha", "meus", "minhas", "para", "das", "dos", "que", "por", "com", "uma", "agora", "lembrar",
        "lembra", "hoje", "ontem", "amanha", "sao", "estao", "esta", "estava", "era", "foi", "ficou",
        "tem", "tinha", "isso", "esse", "essa", "ele", "ela", "tenho", "muito", "ainda", "favor", "nao")
    private fun terms(text: String): Set<String> {
        val folded = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(accents, "")
        return word.findAll(folded).map { it.value }.filter { it.length >= 3 && it !in ignored }.toSet()
    }

    private val revision = Regex("""^(?:na verdade|corrigindo|corre[çc][ãa]o|quis dizer|quer dizer|melhor dizendo)\b""", RegexOption.IGNORE_CASE)
    private val implicitRevision = Regex("""^(?:mudou para|passou para|remarcaram para|ficou para)\b""", RegexOption.IGNORE_CASE)
    private val earlier = Regex("""\b(?:antes|anterior|inicial|original|primeir[oa]|era|mudou|antig[oa]|hist[óo]rico)\b""", RegexOption.IGNORE_CASE)
    private val personalName = Regex(
        """(?:como se chama (?:[oa] )?|qual (?:[ée] )?(?:o )?nome d[oa] )(?:meu|minha) ([\p{L} -]{2,60})[?.!]?""",
        RegexOption.IGNORE_CASE,
    )

    /** Only use after checking the authorized memory source. A bot guess is not a personal fact. */
    fun missingReference(request: String, history: List<OrionChatTurn>): String? {
        val subject = personalName.matchEntire(withoutConversationalOpening(request).trimEnd()) ?: return null
        val topic = terms(subject.groupValues[1])
        if (topic.isEmpty()) return null
        val mentioned = history.takeLast(20).any {
            it.user && it.origin == OrionMemoryOrigin.USER_DECLARED && it.proposal == null &&
                it.archiveId == null && !it.usedSelectedMemory && '?' !in it.text && terms(it.text).containsAll(topic)
        }
        return if (mentioned) null else "Não sei o nome. Pode me dizer?"
    }
    private val followUp = Regex("""^e ((?:d[aeo]s?|em|n[ao]s?) [\p{L}][\p{L}' -]{0,60})\?$""", RegexOption.IGNORE_CASE)
    private val relation = Regex("""^((?:qual [ée]|quais s[ãa]o|quem [ée]|onde fica) [\p{L} -]{1,64}?) (?:d[aeo]s?|em|n[ao]s?) [\p{L}' -]{1,60}\?$""", RegexOption.IGNORE_CASE)

    /** Complete only a parallel information question, never an imperative or an inferred action. */
    internal fun expandQuestion(request: String, history: List<OrionChatTurn>): String? {
        // Spoken questions often end with a period or carry no punctuation at all.
        fun question(text: String) = withoutConversationalOpening(text).trimEnd().removeSuffix(".").removeSuffix("?") + "?"
        val tail = followUp.matchEntire(question(request)) ?: return null
        val recent = history.takeLast(20)
        for (index in recent.lastIndex downTo 1 step 2) {
            val reply = recent[index]
            val previous = recent[index - 1]
            if (reply.user || !previous.user || previous.origin != OrionMemoryOrigin.USER_DECLARED ||
                listOf(previous, reply).any { it.archiveId != null || it.proposal != null || it.usedSelectedMemory }) return null
            val prior = question(previous.text)
            if (followUp.matches(prior)) continue
            val head = relation.matchEntire(prior) ?: return null
            return head.groupValues[1] + " " + tail.groupValues[1] + "?"
        }
        return null
    }

    /** Select whole statements before token budgeting. A generated guess cannot displace
     * an explicit user source. Keep adjacent revisions even when they omit the subject. */
    internal fun evidence(request: String, live: List<OrionChatTurn>): List<OrionChatTurn>? {
        if (live.isEmpty()) return null
        val query = terms(withoutConversationalOpening(request))
        if (query.isEmpty()) return null
        val sources = live.filter { it.user && it.origin == OrionMemoryOrigin.USER_DECLARED && it.proposal == null }
        val matches = sources.map { terms(it.text).intersect(query) }
        // A shared rare name or identifier carries more information than a repeated topic word.
        val weights = matches.flatten().groupingBy { it }.eachCount()
        val scores = matches.map { overlap -> overlap.sumOf { 1.0 / weights.getValue(it) } }
        val best = scores.maxOrNull() ?: return null
        if (best == 0.0) return null
        val selected = mutableListOf<OrionChatTurn>()
        val preserveEarlier = earlier.containsMatchIn(request)
        var following = false
        for ((index, turn) in sources.withIndex()) {
            val text = turn.text.trimStart()
            val related = scores[index] >= best / 2
            // An explicit correction often repeats only the head noun. Its lexical score
            // can be lower than that of the longer (now obsolete) statement.
            val updated = following && '?' !in text && (implicitRevision.containsMatchIn(text) ||
                revision.containsMatchIn(text) && matches[index].any { it in matches[index - 1] })
            if (updated && !preserveEarlier) selected.removeAt(selected.lastIndex)
            following = related || updated
            if (following) selected.add(turn)
        }
        // Prior answers are useful for an explanation or follow-up to a question.
        // Preserve normal conversational context when no user assertion was found.
        if (selected.none { '?' !in it.text }) return null
        return selected
    }
}

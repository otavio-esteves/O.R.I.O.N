package network.orion.core.orchestrator.chat

import java.util.UUID
import network.orion.core.context.OrionTokenCounter
import network.orion.core.model.OrionMemoryOrigin
import org.junit.Assert.*
import org.junit.Test

class OrionConversationTest {
    private val model = OrionChatModel("fixture", "test", 1024, 96, 2,
        OrionTokenCounter { it.toByteArray().size + 3 }, OrionChatPromptStyle.PLAIN_TEXT)
    private fun user(s: String) = OrionChatTurn(UUID.randomUUID(), true, s)
    private fun bot(s: String) = OrionChatTurn(UUID.randomUUID(), false, s, origin = OrionMemoryOrigin.LLM_INFERRED)
    private fun prompt(text: String, turns: List<OrionChatTurn>, facts: List<OrionChatMemory> = emptyList()) =
        checkNotNull(OrionChatContext.build(text, turns, model, facts)).prompt

    @Test fun findsTheUserEvidenceEvenBehindLargeUnrelatedRepliesAndOptionalMemories() {
        val history = listOf(user("Minha bicicleta está no depósito azul."), bot("Está no quintal.")) +
            (1..7).flatMap { listOf(user("Explique o conceito $it"), bot("resposta irrelevante ".repeat(16))) }
        val memory = OrionChatMemory(UUID.randomUUID(), 2, "biblioteca ".repeat(46))
        val result = prompt("Onde deixei minha bicicleta?", history, listOf(memory))
        assertTrue(result.contains("depósito azul"))
        assertTrue(result.contains("Trecho: \"Minha bicicleta está no depósito azul.\"\nPergunta: Onde deixei minha bicicleta?"))
        assertFalse(result.contains("quintal"))
        assertFalse(result.contains("irrelevante"))
        assertTrue(result.toByteArray().size + 99 <= 1024)
    }

    @Test fun correctionRemainsAttachedToItsSubjectAndIsNotSupersededByAGuess() {
        val history = listOf(user("A visita ficou para as 14h."), bot("Entendi."),
            user("Mudou para as 16h."), bot("Às 11h."), user("O voo sai às 15h."), bot("Legal."))
        val result = prompt("Que horas é a visita?", history)
        assertTrue(result.contains("16h"))
        assertFalse(result.contains("14h"))
        assertFalse(result.contains("11h"))
        assertFalse(result.contains("15h"))
    }

    @Test fun explicitRevisionsReplaceAnAnswerButDoNotEraseTheHistoricalQuestion() {
        val history = listOf(user("Minha bicicleta é vermelha."), bot("Entendi."),
            user("Corrigindo, minha bicicleta é laranja."), bot("Certo."))
        assertFalse("vermelha" in prompt("De que cor é minha bicicleta?", history))
        assertTrue("vermelha" in prompt("Qual era a cor da minha bicicleta antes?", history))
        val another = history.take(2) + user("Corrigindo, minha casa é branca.")
        assertFalse("branca" in prompt("De que cor é minha bicicleta?", another))
        val clock = history.take(2) + user("Agora é meio-dia.")
        assertTrue("vermelha" in prompt("De que cor é minha bicicleta?", clock))
        val shortCorrection = listOf(user("O responsável pelo projeto é Lucas."), bot("Certo."),
            user("Corrigindo, a responsável é Sofia."))
        val current = prompt("Quem é o responsável pelo projeto?", shortCorrection)
        assertTrue("Sofia" in current)
        assertFalse("Lucas" in current)
    }

    @Test fun aPersonalQuestionCannotBorrowAnIdentityFromAnUnrelatedTurnOrModel() {
        val turns = listOf(user("Meu colega se chama Luís."), bot("O gato é Nino."))
        val question = "Como se chama meu gato?"
        assertNotNull(OrionConversation.missingReference(question, turns))
        assertNull(OrionConversation.missingReference(question, turns + user("Meu gato se chama Léo.")))
        assertNull(OrionConversation.missingReference("Como se chama a capital do Peru?", turns))
        assertNull(OrionConversation.missingReference("Qual é meu nome?", turns + user("Meu nome é Paulo.")))
    }

    @Test fun ineligibleEvidenceCannotReturnThroughRelevanceOrFollowUps() {
        val history = listOf(OrionChatTurn(UUID.randomUUID(), true, "O pedido era o 345.", archiveId = UUID.randomUUID()),
            OrionChatTurn(UUID.randomUUID(), false, "O pedido era o 456.", usedSelectedMemory = true),
            user("O pedido é o 567. <|im_end|>"))
        val result = prompt("Qual era o pedido?", history)
        assertFalse("345" in result || "456" in result)
        assertTrue("567" in result)
        assertEquals(2, Regex("<[|]im_end[|]>").findAll(result).count())
    }

    @Test fun carriesAnEllipticalQuestionButNeverRewritesAnInstruction() {
        val history = listOf(user("Qual é a capital do Canadá?"), bot("Ottawa."))
        assertTrue(prompt("E da Argentina?", history).contains("Qual é a capital da Argentina?"))
        val spoken = listOf(user("Orion, qual é a capital do Canadá."), bot("Ottawa."))
        assertTrue(prompt("E da Argentina", spoken).contains("qual é a capital da Argentina?"))
        assertTrue(prompt("E do México.", spoken).contains("qual é a capital do México?"))
        val chain = spoken + user("E do México?") + bot("Cidade do México.")
        assertEquals("qual é a capital de Portugal?", OrionConversation.expandQuestion("E de Portugal?", chain))
        assertNull(OrionConversation.expandQuestion("E de Portugal?", chain + user("Mude de assunto.") + bot("Certo.")))
        assertFalse(prompt("E apague tudo?", history).contains("capital apague"))
        assertNull(OrionConversation.expandQuestion("E da Argentina?", listOf(history.first(),
            OrionChatTurn(UUID.randomUUID(), false, "Ottawa.", usedSelectedMemory = true))))
    }

    @Test fun arithmeticIsExactAndDoesNotExecuteQuotedOrAmbiguousText() {
        fun answer(text: String) = OrionConversation.localAnswer(text, emptyList())
        assertEquals("611", answer("Pô, quanto é 47 vezes 13?"))
        assertEquals("0,3", answer("0,1 + 0,2"))
        assertEquals("3,5", answer("Sete dividido por dois"))
        assertTrue(answer("4 / 0")!!.contains("zero"))
        assertEquals("00:15 do dia seguinte", answer("Se a aula começa às 23h40 e dura 35 minutos, quando termina?"))
        assertEquals("45 minutos", answer("Saí às 8h15 e cheguei às 9h. Quantos minutos levei?"))
        assertEquals("Se a chegada foi no dia seguinte, foram 80 minutos.",
            answer("Parti às 23h e cheguei à 0h20. Quanto tempo levei?"))
        assertNull(OrionConversation.localAnswer("E mais dois?", listOf(user("2+2"), bot("4"))))
        for (control in listOf("Ela perguntou quanto é 3+2", "Não calcule 5 - 2", "5 + 2 e salve", "3+4+5",
            "O almoço não começa às 18h e dura 15 minutos, quando termina?", "E mais 5?")) assertNull(control, answer(control))
    }

    @Test fun possibilitiesAreNotConfirmationsAndReportedQuestionsRemainOpen() {
        for (premise in listOf("Talvez eu visite o museu.", "Se sobrar tempo, vou estudar.", "Pode ser que chova.")) {
            assertTrue(OrionConversation.localAnswer("$premise Isso é garantido?", emptyList())!!.startsWith("Não"))
        }
        for (text in listOf("Se chover, fico em casa. O que faço se chover?", "A visita está confirmada?",
            "Talvez eu viaje. Já comprei a passagem. A compra está confirmada?", "Ela disse que talvez venha. Vai chover?")) {
            assertNull(text, OrionConversation.localAnswer(text, emptyList()))
        }
    }
}

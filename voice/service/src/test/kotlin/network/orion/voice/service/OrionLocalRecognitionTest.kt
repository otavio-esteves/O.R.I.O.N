package network.orion.voice.service

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class OrionLocalRecognitionTest {
    @Test fun aShortForeignGreetingOnlyChangesWhenTheAudioYieldsTheCompletePortugueseCall() {
        for (first in listOf("Hello too.", "Hey, you!", "Está por aí, Urion?")) {
            assertTrue(needsPresenceReading(first, 32_000))
            assertEquals("Está por aí, Orion?", selectPresenceReading(first, "Está por aí, Orion?"))
            for (alternative in listOf(null, "", "Orion", "Oi, Orion", "Eu estou aqui, Orion.",
                "Está por aí, Bruno?", "Não está por aí, Orion?", "Está por aí, Orion? Sim."))
                assertEquals(first, selectPresenceReading(first, alternative))
        }
        for (first in listOf("Está por aí, Bruno?", "Está por aí, Orion?", "Hello, meu nome é Bruno.",
            "Você está por aí?", "Orion trabalha na Hello.", "Hi, how are you today?"))
            assertFalse(needsPresenceReading(first, 32_000))
        assertFalse(needsPresenceReading("Hello too", 80_000))
        assertEquals("Hello too", rereadPresence("Hello too") { throw java.io.IOException() })
        assertEquals("Hello too", rereadPresence("Hello too") { throw UnsatisfiedLinkError() })
        assertThrows(CancellationException::class.java) {
            rereadPresence("Hello too") { throw CancellationException() }
        }
        val first = "Você está por aí, Urion?"
        assertEquals(first, selectPresenceReading(first, "Tá por aí, Orion?"))
    }

    @Test fun aSecondReadingCanRecoverTheAddressWithoutChangingTheRequest() {
        for ((heard, rescored, expected) in listOf(
            Triple("Ariel?", "Orion.", "Orion?"),
            Triple("Fala Urion está por aí?", "Fala Orion está por aí?", "Fala Orion está por aí?"),
            Triple("Ariel, tenho uma reunião meio-dia e meia.", "Orion tenho uma reunião meio dia e meia",
                "Orion, tenho uma reunião meio-dia e meia."),
        )) {
            assertEquals(expected, rescoreInteractiveWord(heard) { rescored })
        }
        val heard = "Ariel, tenho uma reunião às duas?"
        for (other in listOf(null, "Ariel, tenho uma reunião às duas?", "Orion, tenho uma reunião às três?",
            "Orion, não tenho uma reunião às duas?")) {
            assertEquals(heard, rescoreInteractiveWord(heard) { other })
        }
        for (text in listOf("Reunião com Ariel.", "Ariel ganhou a eleição.", "Ariel está chegando.", "Qual foi o preço da Embridge?",
            "Crie um lembrete sobre a Enbridge.", "Embridge anunciou os resultados.")) {
            assertNull(rescoreInteractiveWord(text) { error("Context is about a third party") })
        }
    }

    @Test fun reminderVocabularyRequiresAnAcousticMatchInTheRequestSlot() {
        for (heard in listOf("Embridge.", "Tem bridge.", "Embrete.")) {
            assertEquals("Lembrete.", rescoreInteractiveWord(heard) { "Lembrete." })
        }
        assertEquals("Crie um lembrete para pagar o aluguel.", rescoreInteractiveWord(
            "Crie um Embridge para pagar o aluguel.") { "Crie um lembrete para pagar o aluguel." })
        val longer = "Orion, coloque um embrete para buscar a Ana amanhã às nove."
        val corrected = "Orion, coloque um lembrete para buscar a Ana amanhã às nove."
        assertEquals(corrected, rescoreInteractiveWord(longer) { corrected })
        for (uncorroborated in listOf(corrected.replace("nove.", "nove?"), corrected.replace("nove", "dez"),
                corrected.replace("Ana", "Maria"), corrected.replace("coloque", "não coloque"))) {
            assertEquals(longer, rescoreInteractiveWord(longer) { uncorroborated })
        }
        for (candidate in listOf(null, "Enbridge.", "Lembrete para amanhã.")) {
            assertEquals("Enbridge.", rescoreInteractiveWord("Enbridge.") { candidate })
        }
    }

    @Test fun onlyAnExactAcousticNameOrGreetingCanReplaceTheShortTranscript() {
        assertEquals("Orion.", recognizeShortName("Oriental.") { "Orion." })
        assertEquals("Oi, Orion!", recognizeShortName("Wait, we're young.") { "Oi, Orion!" })
        for (unexpected in listOf("Orion Orion.", "Orional.", "Oriental Oriental Orion.", "Orion mandou cancelar.")) {
            assertEquals("Oriental.", recognizeShortName("Oriental.") { unexpected })
        }
        assertEquals("Oriente.", recognizeShortName("Oriente.") { null })
        assertEquals("Não.", recognizeShortName("Não.") { error("Final answer is already clear") })
        assertEquals("Que horas são?", recognizeShortName("Que horas são?") { error("Preserve the question") })
        for (unrelated in listOf("Turimundo.", "Reunião.", "Orientação.", "Bom trabalho.", "Oi!")) {
            assertEquals(unrelated, recognizeShortName(unrelated) { error("Unrelated word needs no second decode") })
        }
        assertEquals("Tenho uma reunião amanhã.", recognizeShortName("Tenho uma reunião amanhã.") {
            error("A complete sentence needs no name hypothesis")
        })
    }
    @Test fun nameBiasCannotEraseOrdinarySpeechOrSupplyTextForAnEmptyHypothesis() {
        for (heard in listOf(null, "", "  ", "…", "Livro.", "Maria.", "Tudo bem.", "Oi, Bruno!",
            "Preciso ir.", "Júlio.", "Oi, Júlio.", "Olha um.", "Why you.", "Meu irmão.", "Fale com Orion.", "Sim, Orion.")) {
            assertEquals(heard, recognizeShortName(heard) { error("Unrelated reading requested name bias") })
        }
        assertEquals("Podium.", recognizeShortName("Podium.") { "Oi, Orion!" })
        assertEquals("Oi, Oriental.", recognizeShortName("Oi, Oriental.") { "Orion." })
        assertEquals("Orion.", recognizeShortName("Podium.") { "Orion." })
        assertEquals("Orion.", recognizeShortName("Turiam.") { "Orion." })
        assertEquals("Oi, Orion.", recognizeShortName("Oi, Burion.") { "Oi, Orion." })
        assertEquals("Orion.", recognizeShortName("Very young.") { "Orion." })
        assertEquals("Oi, Orion.", recognizeShortName("Wait for young.") { "Oi, Orion." })
    }

    @Test fun conversationalBiasRequiresAnAcousticGreetingAndAMatchingQuestion() {
        val full = "Fala, Orion, está por aí?"
        for (rough in listOf("A Laurion está por aí.", "top m aí", "Fala, Orium, está por aí?"))
            assertEquals(full, recognizeAddressedQuestion(rough) { full })
        for (rough in listOf("Fala, Bruno, está por aí?", "Fala, está por aí?", "A loja oriental está por aí?",
            "Bruno está por aí?", "Não está por aí.", "Veja aí.", "Qual é a hora?", "Você sabe qual é a hora?",
            "Tenho uma reunião às onze e meia.", "Fala, Orion, está por aí?"))
            assertEquals(rough, recognizeAddressedQuestion(rough) { error("Unexpected second decode") })
        assertEquals("Top m aí", recognizeAddressedQuestion("Top m aí") { "Top, me dá aí." })
        assertEquals("A Laurion está por aí.", recognizeAddressedQuestion("A Laurion está por aí.") { "Fala, Orion, qual é a hora?" })
    }

    @Test fun heavyWorkPurgesOnlyAfterUseAndBeforeReleasingTheSharedReservation() {
        for (nativeAvailable in listOf(true, false)) {
            val order = mutableListOf<String>()
            val lease = OrionVoiceWorkLease(java.io.Closeable { order.add("unlock") }) {
                order.add("purge")
                if (!nativeAvailable) throw UnsatisfiedLinkError()
            }
            order.add("unloaded")
            lease.close()
            lease.close()
            assertEquals(listOf("unloaded", "purge", "unlock"), order)
        }
    }

    @Test fun decoderFailureDuringLoadingOrInferenceLeavesFallbackAvailable() {
        assertNull(optionalRecognition<String> { throw UnsatisfiedLinkError() })
        assertNull(optionalRecognition<String> { throw IllegalStateException() })
        assertEquals("fala", optionalRecognition { "fala" })
    }

    @Test fun cancellationAndProcessLevelFailuresPropagate() {
        assertThrows(CancellationException::class.java) { optionalRecognition<Unit> { throw CancellationException() } }
        assertThrows(OutOfMemoryError::class.java) { optionalRecognition<Unit> { throw OutOfMemoryError() } }
    }
}

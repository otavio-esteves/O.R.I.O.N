package network.orion.app.resources

import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import network.orion.core.resources.OrionInteractivePower
import network.orion.core.resources.OrionPowerChoice
import org.junit.Assert.*
import org.junit.Test

class OrionForegroundPowerTest {
    @Test fun microphonePermissionDialogKeepsTheQuestionButCannotAnswerForTheUser() = runBlocking {
        val ui = OrionForegroundPower { OrionInteractivePower(3, 4, true) }
        ui.visible(true)
        val id = UUID.randomUUID()
        val ask = async { ui.forInference(id, null) }
        withTimeout(5_000) { ui.question.filterNotNull().first() }
        ui.visible(false, microphonePermissionDialog = id)
        ui.decide(id, true)
        assertFalse(ask.isCompleted)
        assertEquals(id, ui.question.value?.id)
        ui.visible(true)
        ui.decide(id, true)
        assertEquals(OrionPowerChoice.USER_CONFIRMED, ask.await())
    }

    @Test fun voiceAnswerAppliesToOnlyTheVisibleTurnDespiteEscalation() = runBlocking {
        var sample = OrionInteractivePower(10, 2, false)
        val ui = OrionForegroundPower { sample }
        ui.visible(true)
        val session = UUID.randomUUID()
        val start = async { ui.forVoice(session) }
        val prompt = withTimeout(5_000) { ui.question.filterNotNull().first() }
        ui.decide(UUID.randomUUID(), true)
        assertFalse(start.isCompleted)
        ui.decide(prompt.id, true)
        ui.decide(prompt.id, false)
        assertTrue(start.await())
        sample = OrionInteractivePower(0, 6, true)
        assertEquals(OrionPowerChoice.USER_CONFIRMED, ui.forInference(UUID.randomUUID(), session))
        val next = async { ui.forInference(UUID.randomUUID(), session) }
        withTimeout(5_000) { ui.question.filterNotNull().first() }
        ui.visible(false)
        assertNull(next.await())
    }

    @Test fun initiallyNormalPowerDoesNotCountAsAConfirmationAndNoDoesNotStartWork() = runBlocking {
        var sample = OrionInteractivePower(85, 0, false)
        val ui = OrionForegroundPower { sample }
        val id = UUID.randomUUID()
        ui.visible(true)
        assertEquals(OrionPowerChoice.NO_WARNING, ui.forInference(id, null))
        sample = OrionInteractivePower(85, 3, true)
        val ask = async { ui.forInference(id, null) }
        val prompt = withTimeout(5_000) { ui.question.filterNotNull().first() }
        ui.decide(prompt.id, false)
        assertNull(ask.await())
    }
}

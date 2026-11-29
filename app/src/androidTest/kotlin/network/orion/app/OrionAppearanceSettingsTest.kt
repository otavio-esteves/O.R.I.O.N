package network.orion.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import network.orion.core.common.appearance.OrionDisplayMode
import network.orion.core.common.appearance.OrionMaterial
import network.orion.core.common.appearance.OrionPalette
import network.orion.feature.home.OrionHomeEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class OrionAppearanceSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun archiveTaskMarkIsCompactAndReflectsTheCommittedState() {
        val entry = OrionHomeEntry("t1", "Tarefas", "Separar os cabos", "Tarefa · Em aberto", null)
        val record = mutableStateOf(OrionArchiveRecord(entry, checked = false, taskVersion = 2))
        var requests = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                OrionTheme {
                    OrionArchiveScreen(OrionArchivePage(listOf(record.value), emptyList()),
                        open = {}, select = {}, complete = { requests++ })
                }
            }
        }
        val target = compose.onNodeWithContentDescription(entry.title)
        target.assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).assertIsOff().performClick()
        compose.onNodeWithTag("orion_archive_task_mark", useUnmergedTree = true)
            .assertWidthIsEqualTo(16.dp).assertHeightIsEqualTo(16.dp)
        target.assertIsOff()
        compose.runOnIdle {
            assertEquals(1, requests)
            val completed = OrionHomeEntry(entry.id, entry.destination, entry.title, "Tarefa · Concluída", entry.createdAt)
            record.value = OrionArchiveRecord(completed, checked = true)
        }
        target.assertIsOn()
    }

    @Test fun changingThePaletteKeepsTheMaterialAndDisplayModeAfterRecreation() {
        val runtime = checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
        compose.waitUntil(30_000) { runtime.appearance.value != null }
        val before = checkNotNull(runtime.appearance.value)
        fun choose(label: String) {
            val option = compose.onNodeWithText(label)
            option.performScrollTo()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            option.performClick()
        }
        try {
            compose.openOrionDestination("Ajustes")
            compose.onNodeWithText("Temas").performClick()
            choose("Claro")
            compose.waitUntil(10_000) { runtime.appearance.value?.mode == OrionDisplayMode.LIGHT }
            choose("Nuvens")
            compose.waitUntil(10_000) { runtime.appearance.value?.material == OrionMaterial.CLOUDS }
            choose("Preto")
            compose.waitUntil(10_000) { runtime.appearance.value?.palette == OrionPalette.BLACK }
            compose.activityRule.scenario.recreate()
            for (text in listOf("Preto", "Claro", "Nuvens")) compose.onNodeWithText(text).performScrollTo().assertIsSelected()
            choose("Seguir tema do sistema")
            compose.waitUntil(10_000) { runtime.appearance.value?.mode == OrionDisplayMode.SYSTEM }
            compose.onNodeWithText("Seguir tema do sistema").assertIsOn()
            choose("Escuro")
            compose.waitUntil(10_000) { runtime.appearance.value?.mode == OrionDisplayMode.DARK }
            compose.onNodeWithText("Seguir tema do sistema").performScrollTo().assertIsOff()
        } finally {
            runBlocking { check(runtime.setAppearance { before }) }
        }
    }

    @Test fun archiveKeepsAdvancedToolsOnTheirTabsAndRemovesDuplicateManagers() {
        compose.openOrionDestination("Memórias")
        compose.onNodeWithTag("orion_archive").performScrollToNode(hasText("Buscar e selecionar"))
        compose.onNodeWithText("Buscar e selecionar").performClick()
        compose.onNodeWithTag("orion_memories").performScrollToNode(hasText("Buscar memórias"))
        compose.onNodeWithText("O que você quer guardar?").assertDoesNotExist()
        compose.openOrionDestination("Lembretes")
        compose.onNodeWithTag("orion_archive").performScrollToNode(hasText("Alertas e sugestões"))
        compose.onNodeWithText("Alertas e sugestões").performClick()
        compose.onNodeWithTag("orion_reminders").performScrollToNode(hasText("Permitir alertas exatos"))
        compose.onNodeWithText("Do que você quer se lembrar?").assertDoesNotExist()
        compose.openOrionDestination("Timers")
        compose.onNodeWithText("Recursos").assertExists()
        compose.onNodeWithContentDescription("Recursos").performClick()
        for (category in listOf("lembretes", "tarefas", "memórias", "timers")) {
            compose.onNodeWithText("Gerenciar $category").assertDoesNotExist()
        }
        compose.onNodeWithText("Atualizar arquivo").assertExists()
    }

    @Test fun archiveTabsFilterInPlaceAndCreateWithinTheSelectedCategory() {
        val tab = mutableStateOf("Tudo")
        var openedEditor: String? = null
        val task = OrionArchiveRecord(OrionHomeEntry("task", "Tarefas", "Conferir o cabo", "Tarefa · Em aberto", null), checked = false)
        val timer = OrionArchiveRecord(OrionHomeEntry("timer", "Timers", "Passagem de som", "Timer · Em andamento", null))
        val page = OrionArchivePage(listOf(task, timer), emptyList())
        compose.runOnUiThread {
            compose.activity.setContent {
                OrionTheme {
                    OrionArchiveScreen(page, open = { error("Unexpected navigation") }, select = {}, complete = {},
                        tab = tab.value, onTab = { tab.value = it }, create = { openedEditor = it })
                }
            }
        }
        compose.onNodeWithText("Passagem de som").assertExists()
        compose.onNodeWithText("Tarefas").performClick()
        compose.onNodeWithText("Arquivo").assertExists()
        compose.onNodeWithText("Conferir o cabo").assertExists()
        compose.onNodeWithText("Passagem de som").assertDoesNotExist()
        compose.onNodeWithText("Criar tarefa").performClick()
        compose.runOnIdle { assertEquals("Tarefas", openedEditor) }
    }
}

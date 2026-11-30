package network.orion.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class FoundationNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun launcherProvidesAnAdaptiveIconAndThemedSilhouette() {
        val activity = compose.activity
        val icon = activity.packageManager.getApplicationIcon(activity.applicationInfo)
        org.junit.Assert.assertTrue(icon is android.graphics.drawable.AdaptiveIconDrawable)
        val adaptive = icon as android.graphics.drawable.AdaptiveIconDrawable
        org.junit.Assert.assertNotNull(adaptive.foreground)
        org.junit.Assert.assertNotNull(adaptive.background)
        if (android.os.Build.VERSION.SDK_INT >= 33) org.junit.Assert.assertNotNull(adaptive.monochrome)
    }

    @Test fun navigationAndSelectedDestinationSurviveActivityRecreation() {
        compose.waitUntil(30_000) {
            checkNotNull((compose.activity.application as OrionApplication).mainRuntime)
                .health.value.core.readiness.isStartupBarrierOpen
        }
        compose.onNodeWithTag("orion_globe").assertIsDisplayed()
        compose.onNodeWithText("Estou aqui.").assertIsDisplayed()
        compose.onNodeWithText("Diagnóstico").assertDoesNotExist()
        compose.onNodeWithText("Escrever").performClick()
        compose.onNodeWithTag("orion_chat").assertExists()
        compose.onNodeWithText("Início").performClick()
        compose.onNodeWithText("Falar").assertIsDisplayed()

        compose.onNodeWithTag("orion_history_handle").performClick()
        val expanded = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expandido")
        compose.onNodeWithTag("orion_history_handle").assert(expanded)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("orion_history_handle").assert(expanded)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("orion_history_handle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Recolhido"))
        compose.openOrionDestination("Diagnóstico")
        compose.onNodeWithText("Contrato IPC: 1.0").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Contrato IPC: 1.0").assertExists()
        compose.openOrionDestination("Ajustes")
        compose.onNodeWithText("Armazenamento e privacidade").performScrollTo().performClick()
        compose.onNodeWithText("Backup do app: desativado").assertExists()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Temas").assertExists()
        compose.onNodeWithText("Voltar").assertIsDisplayed().performClick()
        compose.onNodeWithTag("orion_globe").assertIsDisplayed()
    }

    @Test fun readOnlyDestinationsAreReachableFromHomeAndRestoreAfterRecreation() {
        compose.openOrionDestination("Dispositivo")
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Bateria").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bateria").assertExists()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Bateria").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bateria").assertExists()
        compose.openOrionDestination("Atividade")
        compose.onNodeWithText("Histórico local de pedidos e alterações.").assertExists()
    }

    @Test fun remindersDestinationRestoresWithoutClaimingAutomaticDelivery() {
        compose.openOrionDestination("Lembretes")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Criar lembrete"))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Lembretes ficam salvos", substring = true))
        compose.onNodeWithText("Lembretes ficam salvos. Abra um lembrete para autorizar um aviso falado ou uma notificação.").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Criar lembrete"))
    }

    @Test fun timersDestinationRestoresWithoutClaimingBackgroundAlerts() {
        compose.openOrionDestination("Timers")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Criar timer"))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Contagem local.", substring = true))
        compose.onNodeWithText("Contagem local. Alertas em segundo plano ainda não estão disponíveis.").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Criar timer"))
    }

    @Test fun userMemoryDestinationRestoresWithExplicitProvenance() {
        compose.openOrionDestination("Memórias")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Guardar memória"))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Guarde uma informação", substring = true))
        compose.onNodeWithText("Guarde uma informação pessoal declarada por você. Nenhuma memória é inferida automaticamente.").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Guardar memória"))
    }

    @Test fun notificationDestinationRestoresAndNeverPostsOnNavigation() {
        val manager = compose.activity.getSystemService(android.app.NotificationManager::class.java)
        val before = manager?.activeNotifications.orEmpty().map { "${it.tag}/${it.id}" }.sorted()
        compose.openOrionDestination("Notificações")
        compose.onNodeWithTag("orion_notifications").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("orion_notifications").assertExists()
        org.junit.Assert.assertEquals(before, manager?.activeNotifications.orEmpty().map { "${it.tag}/${it.id}" }.sorted())
    }
}

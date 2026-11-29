package network.orion.feature.diagnostics

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import network.orion.core.health.*
import network.orion.core.ipc.OrionIpcProtocol
import network.orion.feature.home.OrionInfoRow
import network.orion.feature.home.OrionPageHeading
import network.orion.feature.home.formatOrionEventTime
import network.orion.feature.home.OrionPanel
import network.orion.feature.home.OrionSectionLabel

@Composable
fun DiagnosticsScreen(report: OrionHealthReport, databaseSchemaVersion: Int?, taskQueues: TaskQueueDiagnostics? = null, scheduling: OrionSchedulingDiagnostics? = null,
    platform: OrionPlatformDiagnostics? = null, resourceProfile: String? = null,
    assistantRole: OrionAssistantRoleState? = null, personalizationEnabled: Boolean? = null,
    ambientStatus: String? = null, transcriptHistoryIssue: String? = null, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        OrionPageHeading("Saúde do sistema")
        OrionPanel {
            OrionSectionLabel("Inicialização")
            OrionInfoRow("Core", report.core.readiness.name)
            OrionInfoRow("Health", report.core.status.name)
            OrionInfoRow("Schema Room", databaseSchemaVersion?.toString() ?: "indisponível")
            val protocol = OrionIpcProtocol.CURRENT
            OrionInfoRow("Contrato IPC", "${protocol.protocolMajor}.${protocol.protocolMinor}")
            OrionInfoRow("Última inicialização local", report.lastRecovery?.let { formatOrionEventTime(it) } ?: "não concluída")
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OrionSectionLabel("Dispositivo e assistente")
            OrionInfoRow("Compatibilidade nativa", (platform?.nativeQualification ?: OrionNativeQualification.UNAVAILABLE).name)
            OrionInfoRow("Perfil de recursos", resourceProfile ?: "indisponível")
            assistantRole?.let { OrionInfoRow("Assistente do sistema", it.name) }
            ambientStatus?.let { OrionInfoRow("Escuta ambiental", it) }
            transcriptHistoryIssue?.let { Text(it) }
            Text("Palavra de ativação desativada (DISABLED). Qualificação física adiada.", style = MaterialTheme.typography.bodyMedium)
            OrionInfoRow("Personalização adaptativa", when (personalizationEnabled) {
                true -> "ativada"
                false -> "desativada"
                null -> "indisponível"
            })
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OrionSectionLabel("Memória do processo")
            OrionInfoRow("Classificação do Memory Limiter", when (platform?.memoryLimiterClassification) {
                OrionMemoryLimiterClassification.DEDICATED_REASON_AVAILABLE -> "motivo dedicado disponível"
                OrionMemoryLimiterClassification.DESCRIPTION_FALLBACK_ONLY -> "identificação alternativa por descrição"
                null -> "indisponível"
            })
            OrionInfoRow("Evidência recente de Memory Limiter", when (platform?.memoryLimiterEvidence) {
                OrionMemoryLimiterEvidence.OBSERVED -> "observada"
                OrionMemoryLimiterEvidence.NOT_OBSERVED -> "não observada"
                else -> "indisponível"
            })
        }
        taskQueues?.let { q ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OrionSectionLabel("Filas e execução")
                OrionInfoRow("Ingressos na fila", q.queuedIngress.toString())
                q.ingressCapacity?.let { capacity ->
                    OrionInfoRow("Ingressos da fila geral", "${capacity.stored} de ${capacity.limit}")
                    if (capacity.saturated) Text("Capacidade da fila geral atingida. Novos pedidos dessa fila estão bloqueados.")
                }
                OrionInfoRow("Aguardando confirmação", q.pendingConfirmation.toString())
                OrionInfoRow("Ações em execução", q.runningActions.toString())
                OrionInfoRow("Ações incertas", q.unknownActions.toString())
                OrionInfoRow("Ações para revisão manual", q.manualReviewActions.toString())
                OrionInfoRow("Eventos não publicados", q.pendingEvents.toString())
                Text("Recuperação e agendamento completos: qualificação F4 pendente", style = MaterialTheme.typography.bodyMedium)
            }
        }
        scheduling?.let { q ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OrionSectionLabel("Agendamento")
                if (q.speechFallbacksLastDay > 0) {
                    OrionInfoRow("Avisos falados entregues por notificação nas últimas 24 h", q.speechFallbacksLastDay.toString())
                }
                OrionInfoRow("Lembretes pendentes", q.pendingReminders.toString())
                OrionInfoRow("Entrega aproximada", q.approximateReminders.toString())
                OrionInfoRow("Eventos para revisão", q.deadLetterEvents.toString())
                OrionInfoRow("Alarme exato", q.exactAlarmCapability)
                OrionInfoRow("Manutenção registrada", q.heartbeatRegistered.toString())
                OrionInfoRow("Restrição em segundo plano", q.backgroundRestricted.toString())
                OrionInfoRow("Sinal de Force Stop", q.forceStopSignal)
                OrionInfoRow("Último Force Stop detectado", q.lastForceStopDetectedAt?.let { formatOrionEventTime(it) } ?: "sem evidência")
                OrionInfoRow("Última saída", "${q.lastExitKind ?: "indisponível"} (${q.lastExitReason ?: "?"})")
            }
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OrionSectionLabel("Subsistemas")
            for ((subsystem, status) in report.subsystems) {
                OrionInfoRow(subsystem.name, status.name)
            }
        }
        if (report.core.readiness == CoreReadiness.BLOCKED ||
            report.subsystems[OrionSubsystem.FIELD_KEYS] == OrionHealthStatus.FAILED ||
            report.subsystems[OrionSubsystem.ACTION_OUTBOX] == OrionHealthStatus.FAILED ||
            report.subsystems[OrionSubsystem.EVENT_OUTBOX] == OrionHealthStatus.FAILED) {
            Button(onClick = onRetry, shape = MaterialTheme.shapes.small) { Text("Tentar novamente") }
        }
    }
}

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

@Composable
fun DiagnosticsScreen(report: OrionHealthReport, databaseSchemaVersion: Int?, taskQueues: TaskQueueDiagnostics? = null, scheduling: OrionSchedulingDiagnostics? = null,
    platform: OrionPlatformDiagnostics? = null, resourceProfile: String? = null,
    assistantRole: OrionAssistantRoleState? = null, personalizationEnabled: Boolean? = null,
    ambientStatus: String? = null, transcriptHistoryIssue: String? = null, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Saúde do sistema", style = MaterialTheme.typography.headlineSmall)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Inicialização", style = MaterialTheme.typography.titleMedium)
                Text("Core: ${report.core.readiness}")
                Text("Health: ${report.core.status}")
                Text("Schema Room: ${databaseSchemaVersion ?: "indisponível"}")
                val protocol = OrionIpcProtocol.CURRENT
                Text("Contrato IPC: ${protocol.protocolMajor}.${protocol.protocolMinor}")
                Text("Última inicialização local: ${report.lastRecovery ?: "não concluída"}")
            }
        }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Dispositivo e assistente", style = MaterialTheme.typography.titleMedium)
                Text("Compatibilidade nativa: ${platform?.nativeQualification ?: OrionNativeQualification.UNAVAILABLE}")
                Text("Perfil de recursos: ${resourceProfile ?: "indisponível"}")
                if (assistantRole != null) Text("Assistente do sistema: ${assistantRole.name}")
                ambientStatus?.let { Text("Escuta ambiental: $it") }
                transcriptHistoryIssue?.let { Text(it) }
                Text("Palavra de ativação desativada (DISABLED). Qualificação física adiada.")
                Text("Personalização adaptativa: " + when (personalizationEnabled) {
                    true -> "ativada"
                    false -> "desativada"
                    null -> "indisponível"
                })
            }
        }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Memória do processo", style = MaterialTheme.typography.titleMedium)
                Text("Classificação do Memory Limiter: " + when (platform?.memoryLimiterClassification) {
                    OrionMemoryLimiterClassification.DEDICATED_REASON_AVAILABLE -> "motivo dedicado disponível"
                    OrionMemoryLimiterClassification.DESCRIPTION_FALLBACK_ONLY -> "identificação alternativa por descrição"
                    null -> "indisponível"
                })
                Text("Evidência recente de Memory Limiter: " + when (platform?.memoryLimiterEvidence) {
                    OrionMemoryLimiterEvidence.OBSERVED -> "observada"
                    OrionMemoryLimiterEvidence.NOT_OBSERVED -> "não observada"
                    else -> "indisponível"
                })
            }
        }
        taskQueues?.let { q ->
            Text("Filas e execução", style = MaterialTheme.typography.titleMedium)
            Text("Ingressos na fila: ${q.queuedIngress}")
            q.ingressCapacity?.let { capacity ->
                Text("Ingressos da fila geral: ${capacity.stored} de ${capacity.limit}")
                if (capacity.saturated) Text("Capacidade da fila geral atingida. Novos pedidos dessa fila estão bloqueados.")
            }
            Text("Aguardando confirmação: ${q.pendingConfirmation}")
            Text("Ações em execução: ${q.runningActions}")
            Text("Ações incertas: ${q.unknownActions}")
            Text("Ações para revisão manual: ${q.manualReviewActions}")
            Text("Eventos não publicados: ${q.pendingEvents}")
            Text("Recuperação e agendamento completos: qualificação F4 pendente")
        }
        scheduling?.let { q ->
            Text("Agendamento", style = MaterialTheme.typography.titleMedium)
            if (q.speechFallbacksLastDay > 0) Text("Avisos falados entregues por notificação nas últimas 24 h: ${q.speechFallbacksLastDay}")
            Text("Lembretes pendentes: ${q.pendingReminders}")
            Text("Entrega aproximada: ${q.approximateReminders}")
            Text("Eventos para revisão: ${q.deadLetterEvents}")
            Text("Alarme exato: ${q.exactAlarmCapability}")
            Text("Manutenção registrada: ${q.heartbeatRegistered}")
            Text("Restrição em segundo plano: ${q.backgroundRestricted}")
            Text("Sinal de Force Stop: ${q.forceStopSignal}")
            Text("Último Force Stop detectado: ${q.lastForceStopDetectedAt ?: "sem evidência"}")
            Text("Última saída: ${q.lastExitKind ?: "indisponível"} (${q.lastExitReason ?: "?"})")
        }
        HorizontalDivider()
        Text("Subsistemas", style = MaterialTheme.typography.titleMedium)
        for ((subsystem, status) in report.subsystems) {
            Text("${subsystem.name}: $status", style = MaterialTheme.typography.bodyMedium)
        }
        if (report.core.readiness == CoreReadiness.BLOCKED ||
            report.subsystems[OrionSubsystem.FIELD_KEYS] == OrionHealthStatus.FAILED ||
            report.subsystems[OrionSubsystem.ACTION_OUTBOX] == OrionHealthStatus.FAILED ||
            report.subsystems[OrionSubsystem.EVENT_OUTBOX] == OrionHealthStatus.FAILED) {
            Button(onClick = onRetry) { Text("Tentar novamente") }
        }
    }
}

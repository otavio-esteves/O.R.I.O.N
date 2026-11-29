package network.orion.app.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.Duration
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import network.orion.app.reminders.formatReminderTime
import network.orion.core.commands.reminders.CreateReminderResult
import network.orion.core.ipc.OrionVoiceSource
import network.orion.core.orchestrator.reminders.ReminderGateway
import network.orion.core.time.AndroidOrionClock
import network.orion.feature.home.OrionPageHeading
import network.orion.feature.home.OrionPanel
import network.orion.feature.home.OrionSectionLabel
import network.orion.voice.ipc.OrionTranscriptArchiveResult

@Composable
internal fun OrionTranscriptHistoryScreen(
    history: OrionTranscriptHistory?,
    reminders: ReminderGateway? = null,
    openReminders: () -> Unit = {},
) {
    if (history == null) {
        Column(Modifier.padding(vertical = 24.dp)) {
            OrionPageHeading("Histórico de transcrições", "Histórico indisponível. Consulte o diagnóstico.")
        }
        return
    }
    val updates by history.updates.collectAsState()
    val issue by history.issue.collectAsState()
    val work = rememberCoroutineScope()
    val context = LocalContext.current
    val clock = remember(context) { AndroidOrionClock(context.contentResolver) }
    var cursors by remember(history) { mutableStateOf(listOf<OrionTranscriptCursor?>(null)) }
    var page by remember(history) { mutableStateOf<OrionTranscriptPage?>(null) }
    var loaded by remember(history) { mutableStateOf(false) }
    var busy by remember(history) { mutableStateOf(false) }
    var error by remember(history) { mutableStateOf(false) }
    var reminderError by remember(history) { mutableStateOf(false) }
    var deletion by remember(history) { mutableStateOf<TranscriptDeletion?>(null) }
    val formatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
            .withLocale(Locale.forLanguageTag("pt-BR")).withZone(ZoneId.systemDefault())
    }

    LaunchedEffect(history, updates, cursors) {
        val cursor = cursors.last()
        val next = withContext(Dispatchers.IO) { history.page(cursor) }
        if (next != null && next.entries.isEmpty() && cursors.size > 1) {
            cursors = cursors.dropLast(1)
        } else {
            page = next
            loaded = true
        }
    }

    fun change(resetPage: Boolean = false, operation: () -> Boolean) {
        busy = true
        error = false
        work.launch {
            try {
                val done = withContext(Dispatchers.IO) { operation() }
                error = !done
                if (done && resetPage) cursors = listOf(null)
            } finally { busy = false }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { OrionPageHeading("Histórico de transcrições") }
        item {
            val since = page?.enabledSince
            val enabled = since != null
            OrionPanel {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = enabled, enabled = page != null && !busy, role = Role.Switch,
                        onValueChange = { allow -> change { history.setEnabled(allow) } },
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Guardar transcrições", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = enabled, onCheckedChange = null, enabled = page != null && !busy)
                }
                Text("Guarda no aparelho os textos das sessões de voz e da escuta ambiental, que pode incluir vozes ao redor. Ao desligar, os registros anteriores continuam disponíveis para consulta e exclusão.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (since != null) Text("Guardando desde ${formatter.format(since)}.", style = MaterialTheme.typography.bodySmall)
            }
        }
        issue?.historyIssueLabel()?.let { label -> item { Text(label) } }
        if (error) item {
            Text("Não foi possível aplicar a alteração ao histórico.", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (reminderError) item {
            Text("Não foi possível preparar o lembrete para revisão.", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        val visible = page
        when {
            visible == null -> item {
                Text(if (loaded) "Histórico indisponível. Consulte o diagnóstico." else "Carregando histórico…")
            }
            visible.entries.isEmpty() -> item { Text("Nenhuma transcrição guardada.") }
            else -> {
                item {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        OrionSectionLabel("Transcrições guardadas")
                        TextButton(onClick = { deletion = TranscriptDeletion.All }, enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Text("Apagar todo o histórico")
                        }
                    }
                }
                items(visible.entries, key = { it.id }) { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val source = when (entry.source) {
                            OrionVoiceSource.AMBIENT_QUALIFICATION -> "Escuta ambiental"
                            OrionVoiceSource.PUSH_TO_TALK -> "Sessão de voz"
                            null -> "Origem indisponível"
                        }
                        Text("${formatter.format(entry.capturedAt)} · $source", Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(entry.text ?: "Texto indisponível.", style = MaterialTheme.typography.bodyLarge)
                        if (reminders != null && entry.source != null) {
                            val draft = remember(entry, formatter) {
                                entry.text?.let { OrionAmbientCommitment.parseForReview(it, entry.capturedAt, formatter.zone) }
                                    ?.prepareReview(UUID.fromString(entry.id), UUID.randomUUID(), entry.capturedAt)
                            }
                            if (draft != null) {
                                val valid by produceState(draft.scheduledAt > clock.wallNow(), draft) {
                                    while (true) {
                                        val remaining = Duration.between(clock.wallNow(), draft.scheduledAt)
                                        value = remaining > Duration.ZERO
                                        if (!value) break
                                        delay(remaining.toMillis().coerceIn(1L, 60_000L))
                                    }
                                }
                                if (valid) {
                                    TextButton(enabled = !busy, onClick = {
                                        if (draft.scheduledAt <= clock.wallNow()) return@TextButton
                                        busy = true
                                        reminderError = false
                                        work.launch {
                                            try {
                                                val result = reminders.create(draft)
                                                if (result == CreateReminderResult.QUEUED) openReminders()
                                                else reminderError = true
                                            } finally { busy = false }
                                        }
                                    }) {
                                        Text("Revisar “${draft.title}” para ${formatReminderTime(draft.scheduledAt, draft.zoneId)}")
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { deletion = TranscriptDeletion.One(entry.id) }, enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Text("Apagar transcrição")
                        }
                    }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (cursors.size > 1) {
                            OutlinedButton(onClick = { cursors = cursors.dropLast(1) }, enabled = !busy, shape = MaterialTheme.shapes.small) {
                                Text("Mais recentes")
                            }
                        }
                        visible.nextCursor?.let { next ->
                            OutlinedButton(onClick = { cursors = cursors + next }, enabled = !busy, shape = MaterialTheme.shapes.small) {
                                Text("Mais antigas")
                            }
                        }
                    }
                }
            }
        }
    }

    deletion?.let { target ->
        val all = target == TranscriptDeletion.All
        AlertDialog(
            onDismissRequest = { deletion = null },
            title = { Text(if (all) "Apagar todo o histórico?" else "Apagar esta transcrição?") },
            text = { Text(if (all) "Todos os textos guardados serão excluídos do histórico." else "O texto será excluído do histórico.") },
            confirmButton = {
                TextButton(onClick = {
                    deletion = null
                    change(resetPage = all) {
                        when (target) {
                            TranscriptDeletion.All -> history.deleteAll()
                            is TranscriptDeletion.One -> history.delete(UUID.fromString(target.id))
                        }
                    }
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Apagar") }
            },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("Cancelar") } },
        )
    }
}

internal fun OrionTranscriptArchiveResult.historyIssueLabel(): String? = when (this) {
    OrionTranscriptArchiveResult.CAPACITY_REACHED -> "O histórico atingiu um limite de armazenamento. Novas transcrições podem deixar de ser guardadas."
    OrionTranscriptArchiveResult.LOW_STORAGE -> "Espaço livre insuficiente para guardar novas transcrições."
    OrionTranscriptArchiveResult.KEY_UNAVAILABLE -> "A chave do histórico está indisponível."
    OrionTranscriptArchiveResult.UNAVAILABLE -> "Falha ao acessar o armazenamento do histórico."
    else -> null
}

private sealed interface TranscriptDeletion {
    data object All : TranscriptDeletion
    data class One(val id: String) : TranscriptDeletion
}

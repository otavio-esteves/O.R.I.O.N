package network.orion.feature.timers

import network.orion.feature.home.*
import java.util.UUID
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import network.orion.core.commands.timers.*
import network.orion.core.orchestrator.timers.*
import network.orion.core.queries.timers.*

/** Sensitive drafts stay in transient memory; only submitted requests enter encrypted Core storage. */
@Composable
fun TimersScreen(gateway: TimerGateway, recoveryVersion: Instant? = null, initialTitle: String = "", initialSeconds: Long = 300L,
    editor: Boolean = false, sourcePhrase: String? = null,
    onCloseEditor: () -> Unit = {}, onCreated: (UUID) -> Unit = {}, pendingTargetId: UUID? = null,
) {
    if (editor) {
        TimerEditor(gateway, initialTitle, initialSeconds, sourcePhrase, onCloseEditor, onCreated, pendingTargetId)
        return
    }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var seconds by remember(initialSeconds) { mutableStateOf(initialSeconds.toString()) }
    var submission by remember { mutableStateOf<CreateTimer?>(null) }
    var rows by remember { mutableStateOf<List<TimerSummary>?>(null) }
    var next by remember { mutableStateOf<UUID?>(null) }
    var pending by remember { mutableStateOf<List<TimerConfirmation>>(emptyList()) }
    var activeWork by remember { mutableIntStateOf(0) }
    val busy = activeWork > 0
    val durationSeconds = seconds.toLongOrNull()
    val validDuration = durationSeconds != null && durationSeconds in 1L..31_536_000L
    var message by remember { mutableStateOf<String?>(null) }
    suspend fun reload() {
        val page = gateway.list(GetTimers())
        rows = page?.items; next = page?.next
        pending = gateway.pending()
        if (page == null) message = "Timers indisponíveis. Consulte o diagnóstico."
        else if (message == "Timers indisponíveis. Consulte o diagnóstico.") message = null
    }
    fun run(block: suspend () -> Unit) {
        if (activeWork > 0) return
        activeWork++ // Set synchronously before launch: rapid taps cannot mint duplicate requests.
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Não foi possível concluir. Atualize para consultar o estado do pedido." }
            finally { activeWork-- }
        }
    }
    fun confirm(action: TimerConfirmation) = run {
        message = when (gateway.confirm(action.actionId, action.version)) {
            TimerOperationOutcome.APPLIED -> if (action.operation == TimerOperation.CREATE) "Timer iniciado." else "Timer cancelado."
            TimerOperationOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
            TimerOperationOutcome.REJECTED -> "Pedido desatualizado ou confirmação expirada. Atualize e confirme novamente."
            TimerOperationOutcome.UNAVAILABLE -> "Confirmação não recebida. Tente novamente."
        }
        reload()
    }
    fun dismiss(action: TimerConfirmation) = run {
        message = when (gateway.dismiss(action.actionId, action.version)) {
            TimerOperationOutcome.APPLIED -> "Pedido descartado."
            TimerOperationOutcome.QUEUED -> "Descarte recebido. Atualize para consultar o resultado."
            else -> "Não foi possível descartar. Atualize o pedido."
        }; reload()
    }
    LaunchedEffect(gateway, recoveryVersion) {
        activeWork++
        try { gateway.processPending(); reload() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "Timers indisponíveis. Consulte o diagnóstico." }
        finally { activeWork-- }
    }
    LaunchedEffect(gateway, recoveryVersion, lifecycleOwner) {
        // Composition can remain alive while its Activity is stopped. Cancel the
        // polling child immediately below STARTED; resume without resetting UI state.
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(1000)
                val visibleTimers = rows.orEmpty()
                if (activeWork == 0 && visibleTimers.isNotEmpty()) {
                    // Claim UI work before the first suspension. Keep the selected page/cursor
                    // and pending previews; a timer tick never drains mutable ingress.
                    activeWork++
                    try {
                        val refreshed = ArrayList<TimerSummary>(visibleTimers.size)
                        for (row in visibleTimers) refreshed += gateway.status(GetTimerStatus(row.timerId)) ?: row
                        rows = refreshed
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = "Não foi possível atualizar a contagem. Atualize para consultar o estado." }
                    finally { activeWork-- }
                }
            }
        }
    }
    val readableTargets = rows.orEmpty().filter { it.state != TimerState.CANCELLED && it.contentState == TimerContentState.READABLE }
        .mapTo(mutableSetOf()) { it.timerId }
    val (attached, separate) = pending.partition {
        it.operation == TimerOperation.CANCEL && it.title != null && it.targetId in readableTargets
    }
    val cancellations = attached.groupBy { it.targetId }
    LazyColumn(contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().testTag("orion_timers").semantics {
        stateDescription = if (busy) "Carregando timers" else "Timers atualizados"
    }) {
        item {
            Text("Timers", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text("Contagem local. Alertas em segundo plano ainda não estão disponíveis.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { if (activeWork == 0) { title = it; submission = null } },
                        label = { Text("Nome do timer") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = seconds, onValueChange = { if (!busy) { seconds = it; submission = null } },
                        label = { Text("Duração em segundos") }, enabled = !busy, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = seconds.isNotEmpty() && !validDuration,
                        supportingText = if (seconds.isNotEmpty() && !validDuration) {
                            { Text("Use um número inteiro de 1 a 31.536.000 segundos.") }
                        } else null,
                        modifier = Modifier.fillMaxWidth())
                    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
                        enabled = !busy && title.isNotBlank() && validDuration, onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        val command = submission ?: CreateTimer(UUID.randomUUID(), title, checkNotNull(durationSeconds) * 1000, UUID.randomUUID(), UUID.randomUUID()).also { submission = it }
                        run {
                            when (gateway.create(command)) {
                                CreateTimerResult.QUEUED -> { title = ""; submission = null; message = "Falta confirmar para iniciar a contagem." }
                                CreateTimerResult.REJECTED -> message = "Revise o título ou atualize o estado do pedido."
                                CreateTimerResult.UNAVAILABLE -> message = "Pedido não recebido. Tente novamente quando o app estiver pronto."
                            }
                            reload()
                        }
                    }) { Text("Revisar timer") }
                }
            }
        }
        message?.let { feedback -> item { Text(feedback, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (separate.isNotEmpty()) item {
            Text("Aguardando sua confirmação", modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
        }
        items(separate, key = { "pending/${it.actionId}" }) { action ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_timer_confirmation")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val verb = when (action.operation) { TimerOperation.CREATE -> "Criar"; TimerOperation.CANCEL -> "Cancelar" }
                    Text("$verb este timer?", style = MaterialTheme.typography.titleMedium)
                    action.durationMillis?.let { Text(if (it % 1000 == 0L) "Duração: ${it / 1000} segundos" else "Duração: $it ms") }
                    Text(action.title ?: "Conteúdo indisponível ou pedido desatualizado. Descarte este pedido e tente novamente.")
                    Column {
                        Button(enabled = !busy && action.title != null, onClick = { confirm(action) }) {
                            Text(when (action.operation) { TimerOperation.CREATE -> "Confirmar criação"; TimerOperation.CANCEL -> "Confirmar cancelamento" })
                        }
                        TextButton(enabled = !busy, onClick = { dismiss(action) }) { Text("Descartar pedido") }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Seus timers", modifier = Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = !busy, onClick = { run { gateway.processPending(); reload() } }) { Text("Atualizar") }
            }
        }
        if (rows?.isEmpty() == true && !busy) item {
            Text("Você ainda não criou nenhum timer.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows.orEmpty(), key = { "timer/${it.timerId}" }) { timer ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_timer_row")) {
                Column(Modifier.padding(16.dp)) {
                    Text(timer.title ?: "Nome do timer indisponível", style = MaterialTheme.typography.titleMedium)
                    Text(when (timer.state) { TimerState.ACTIVE -> "Em andamento"; TimerState.ELAPSED -> "Tempo esgotado"; TimerState.CANCELLED -> "Cancelado" })
                    OrionCreatedAt(timer.createdAt, "Criado em")
                    timer.remainingMillis?.let { remaining ->
                        val secondsLeft = (remaining + 999) / 1000
                        val countdown = when {
                            secondsLeft >= 3600 -> "${secondsLeft / 3600} h ${secondsLeft / 60 % 60} min ${secondsLeft % 60} s"
                            secondsLeft >= 60 -> "${secondsLeft / 60} min ${secondsLeft % 60} s"
                            else -> "$secondsLeft s"
                        }
                        Text(countdown, style = MaterialTheme.typography.headlineSmall)
                    } ?: Text("Relógio indisponível")
                    if (timer.clockBasis == TimerClockBasis.WALL_FALLBACK) Text("Estimativa após reinício baseada no relógio civil.")
                    if (timer.state != TimerState.CANCELLED && timer.contentState == TimerContentState.READABLE) {
                        val cancelling = cancellations[timer.timerId].orEmpty()
                        OutlinedButton(enabled = !busy && cancelling.isEmpty(), shape = MaterialTheme.shapes.small, onClick = { run {
                            val command = CancelTimer(timer.timerId, timer.version, UUID.randomUUID(), UUID.randomUUID())
                            message = when (gateway.change(command)) {
                                TimerStatusResult.QUEUED -> "Falta confirmar o cancelamento."
                                TimerStatusResult.REJECTED -> "O timer mudou. Atualize e tente novamente."
                                TimerStatusResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente."
                            }
                            reload()
                        } }) { Text("Cancelar timer") }
                        cancelling.forEach { action ->
                            OrionConfirmationBranch(onDismiss = { dismiss(action) }, onConfirm = { confirm(action) }, enabled = !busy)
                        }
                    }
                }
            }
        }
        if (next != null) item {
            TextButton(enabled = !busy, onClick = { run {
                val page = gateway.list(GetTimers(next))
                if (page == null) message = "Não foi possível carregar mais timers."
                else { rows = rows.orEmpty() + page.items; next = page.next }
            } }) { Text("Carregar mais") }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun TimerEditor(gateway: TimerGateway, initialTitle: String, initialSeconds: Long, sourcePhrase: String?,
    onClose: () -> Unit, onCreated: (UUID) -> Unit, pendingTargetId: UUID?) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    val initial = initialSeconds.takeIf { initialTitle.isNotBlank() || sourcePhrase != null }
        var hours by remember(initial) { mutableStateOf(initial?.let { (it / 3600).toString() }.orEmpty()) }
        var minutes by remember(initial) { mutableStateOf(initial?.let { (it % 3600 / 60).toString() }.orEmpty()) }
        var seconds by remember(initial) { mutableStateOf(initial?.let { (it % 60).toString() }.orEmpty()) }
        val h = hours.toLongOrNull() ?: 0L
        val m = minutes.toLongOrNull() ?: 0L
        val s = seconds.toLongOrNull() ?: 0L
        val duration = (h * 3600 + m * 60 + s) * 1000L
    OrionCommandForm("timer", "Confirmar timer", "Nome do timer", title, { title = it }, sourcePhrase,
        valid = title.isNotBlank() && m <= 59 && s <= 59 && duration in 1..OrionCreateTimerPreparer.MAX_DURATION_MILLIS,
        onClose = onClose, onCreated = onCreated, pendingTargetId = pendingTargetId,
        invalidMessage = if (title.isBlank()) "Dê um nome antes de confirmar." else "Informe uma duração entre um segundo e 365 dias.",
        beforeSubject = {
            OrionDurationPlate(hours, minutes, seconds, { hours = it }, { minutes = it }, { seconds = it })
            if (m > 59 || s > 59 || duration > OrionCreateTimerPreparer.MAX_DURATION_MILLIS)
                Text("Use até 59 minutos e segundos por campo e até 365 dias de duração.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        },
        create = { target, key, trace ->
            when (gateway.create(CreateTimer(target, title, duration, key, trace))) {
                CreateTimerResult.QUEUED -> OrionFormAdmission.QUEUED
                CreateTimerResult.REJECTED -> OrionFormAdmission.REJECTED
                CreateTimerResult.UNAVAILABLE -> OrionFormAdmission.UNAVAILABLE
            }
        },
        findConfirmation = { target ->
            gateway.pending().singleOrNull { it.operation == TimerOperation.CREATE && it.targetId == target }
                ?.let {
                    val name = it.title ?: return@let null
                    val durationMs = it.durationMillis ?: return@let null
                    val total = durationMs / 1000L
                    val durationLabel = "%02d:%02d:%02d".format(java.util.Locale.ROOT, total / 3600, total / 60 % 60, total % 60)
                    OrionFormConfirmation(it.actionId, it.version, "$name\nDuração · $durationLabel")
                }
        },
        confirm = { gateway.confirm(it.id, it.version).formOutcome() },
        dismiss = { gateway.dismiss(it.id, it.version).formOutcome() },
        modifier = Modifier.testTag("orion_timers_editor"),
    )
}

private fun TimerOperationOutcome.formOutcome(): OrionFormOutcome = when (this) {
    TimerOperationOutcome.APPLIED -> OrionFormOutcome.APPLIED
    TimerOperationOutcome.QUEUED -> OrionFormOutcome.QUEUED
    TimerOperationOutcome.REJECTED -> OrionFormOutcome.REJECTED
    TimerOperationOutcome.UNAVAILABLE -> OrionFormOutcome.UNAVAILABLE
}

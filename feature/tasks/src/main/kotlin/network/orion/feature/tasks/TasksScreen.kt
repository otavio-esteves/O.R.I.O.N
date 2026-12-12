package network.orion.feature.tasks

import network.orion.feature.home.*
import java.util.UUID
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import network.orion.core.commands.tasks.*
import network.orion.core.orchestrator.tasks.*
import network.orion.core.queries.OrionRecordCursor
import network.orion.core.queries.tasks.*

/** Sensitive drafts stay in transient memory; only submitted requests enter encrypted Core storage. */
@Composable
fun TasksScreen(gateway: TaskGateway, recoveryVersion: Instant? = null,
    initialTitle: String = "", editor: Boolean = false, sourcePhrase: String? = null,
    onCloseEditor: () -> Unit = {}, onCreated: (UUID) -> Unit = {}, pendingTargetId: UUID? = null,
) {
    if (editor) {
        TaskEditor(gateway, initialTitle, sourcePhrase, onCloseEditor, onCreated, pendingTargetId)
        return
    }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var title by remember { mutableStateOf("") }
    var submission by remember { mutableStateOf<CreateTask?>(null) }
    var rows by remember { mutableStateOf<List<TaskSummary>?>(null) }
    var next by remember { mutableStateOf<OrionRecordCursor?>(null) }
    var pending by remember { mutableStateOf<List<TaskConfirmation>>(emptyList()) }
    var activeWork by remember { mutableIntStateOf(0) }
    val busy = activeWork > 0
    var message by remember { mutableStateOf<String?>(null) }
    suspend fun reload() {
        val page = gateway.list(GetTasks())
        rows = page?.items; next = page?.next
        pending = gateway.pending()
        if (page == null) message = "Tarefas indisponíveis. Consulte o diagnóstico."
        else if (message == "Tarefas indisponíveis. Consulte o diagnóstico.") message = null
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
    fun confirm(action: TaskConfirmation) = run {
        message = when (gateway.confirm(action.actionId, action.version)) {
            TaskOperationOutcome.APPLIED -> "Alteração concluída."
            TaskOperationOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
            TaskOperationOutcome.REJECTED -> "Pedido desatualizado ou confirmação expirada. Atualize e confirme novamente."
            TaskOperationOutcome.UNAVAILABLE -> "Confirmação não recebida. Tente novamente."
        }
        reload()
    }
    fun dismiss(action: TaskConfirmation) = run {
        message = when (gateway.dismiss(action.actionId, action.version)) {
            TaskOperationOutcome.APPLIED -> "Pedido descartado."
            TaskOperationOutcome.QUEUED -> "Descarte recebido. Atualize para consultar o resultado."
            else -> "Não foi possível descartar. Atualize o pedido."
        }; reload()
    }
    LaunchedEffect(gateway, recoveryVersion) {
        activeWork++
        try { gateway.processPending(); reload() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "Tarefas indisponíveis. Consulte o diagnóstico." }
        finally { activeWork-- }
    }
    val readableTargets = rows.orEmpty().filter { it.state == TaskState.OPEN && it.contentState == TaskContentState.READABLE }
        .mapTo(mutableSetOf()) { it.taskId }
    val (attached, separate) = pending.partition {
        it.operation == TaskOperation.CANCEL && it.title != null && it.targetId in readableTargets
    }
    val cancellations = attached.groupBy { it.targetId }
    LazyColumn(contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().testTag("orion_tasks").semantics {
        stateDescription = if (busy) "Carregando tarefas" else "Tarefas atualizadas"
    }) {
        item { OrionPageHeading("Tarefas") }
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { if (activeWork == 0) { title = it; submission = null } },
                        label = { Text("O que você precisa fazer?") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
                        enabled = !busy && title.isNotBlank(), onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        val command = submission ?: CreateTask(UUID.randomUUID(), title, UUID.randomUUID(), UUID.randomUUID()).also { submission = it }
                        run {
                            when (gateway.create(command)) {
                                CreateTaskResult.QUEUED -> { title = ""; submission = null; message = "Falta confirmar para salvar a tarefa." }
                                CreateTaskResult.REJECTED -> message = "Revise o título ou atualize o estado do pedido."
                                CreateTaskResult.UNAVAILABLE -> message = "Pedido não recebido. Tente novamente quando o app estiver pronto."
                            }
                            reload()
                        }
                    }) { Text("Revisar tarefa") }
                }
            }
        }
        message?.let { feedback -> item { Text(feedback, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (separate.isNotEmpty()) item {
            Text("Aguardando sua confirmação", modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
        }
        items(separate, key = { "pending/${it.actionId}" }) { action ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_task_confirmation")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val verb = when (action.operation) { TaskOperation.CREATE -> "Criar"; TaskOperation.COMPLETE -> "Concluir"; TaskOperation.CANCEL -> "Cancelar" }
                    Text("$verb esta tarefa?", style = MaterialTheme.typography.titleMedium)
                    Text(action.title ?: "Conteúdo indisponível ou pedido desatualizado. Descarte este pedido e tente novamente.")
                    Column {
                        Button(shape = MaterialTheme.shapes.small, enabled = !busy && action.title != null, onClick = { confirm(action) }) {
                            Text(when (action.operation) { TaskOperation.CREATE -> "Confirmar criação"; TaskOperation.COMPLETE -> "Confirmar conclusão"; TaskOperation.CANCEL -> "Confirmar cancelamento" })
                        }
                        TextButton(enabled = !busy, onClick = { dismiss(action) }) { Text("Descartar pedido") }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Tarefas salvas", modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = !busy, onClick = { run { gateway.processPending(); reload() } }) { Text("Atualizar") }
            }
        }
        if (rows?.isEmpty() == true && !busy) item {
            Text("Você ainda não tem tarefas salvas.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows.orEmpty(), key = { "task/${it.taskId}" }) { task ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_task_row")) {
                Column(Modifier.padding(16.dp)) {
                    val readable = task.contentState == TaskContentState.READABLE
                    val actionable = task.state == TaskState.OPEN && readable
                    val cancelling = cancellations[task.taskId].orEmpty()
                    fun change(complete: Boolean) = run {
                        val key = UUID.randomUUID()
                        val trace = UUID.randomUUID()
                        val command = if (complete) CompleteTask(task.taskId, task.version, key, trace)
                            else CancelTask(task.taskId, task.version, key, trace)
                        message = when (gateway.change(command)) {
                            TaskStatusResult.QUEUED -> "Pedido recebido. Aguardando sua confirmação."
                            TaskStatusResult.REJECTED -> "A tarefa mudou. Atualize e tente novamente."
                            TaskStatusResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente."
                        }
                        reload()
                    }
                    val status = when (task.state) {
                        TaskState.OPEN -> "Aberta"
                        TaskState.COMPLETED -> "Concluída"
                        TaskState.CANCELLED -> "Cancelada"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(modifier = Modifier.size(48.dp)
                            .toggleable(value = task.state == TaskState.COMPLETED, enabled = actionable && !busy && cancelling.isEmpty(),
                                role = Role.Checkbox, onValueChange = { change(true) })
                            .semantics { contentDescription = "Concluir"; stateDescription = status },
                            contentAlignment = Alignment.Center) {
                            Checkbox(checked = task.state == TaskState.COMPLETED, onCheckedChange = null,
                                enabled = task.state != TaskState.CANCELLED, modifier = Modifier.size(18.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(task.title ?: "Conteúdo da tarefa indisponível", style = MaterialTheme.typography.titleMedium)
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OrionCreatedAt(task.createdAt, "Criada em")
                        }
                    }
                    if (actionable) {
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(enabled = !busy && cancelling.isEmpty(), onClick = { change(false) },
                            shape = MaterialTheme.shapes.small) { Text("Cancelar tarefa") }
                        cancelling.forEach { action ->
                            OrionConfirmationBranch(onDismiss = { dismiss(action) }, onConfirm = { confirm(action) }, enabled = !busy)
                        }
                    }
                }
            }
        }
        if (next != null) item {
            TextButton(enabled = !busy, onClick = { run {
                val page = gateway.list(GetTasks(next))
                if (page == null) message = "Não foi possível carregar mais tarefas."
                else { rows = rows.orEmpty() + page.items; next = page.next }
            } }) { Text("Carregar mais") }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun TaskEditor(gateway: TaskGateway, initialTitle: String, sourcePhrase: String?,
    onClose: () -> Unit, onCreated: (UUID) -> Unit, pendingTargetId: UUID?) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    OrionCommandForm("tarefa", "Criar tarefa", "Tarefa", title, { title = it }, sourcePhrase,
        valid = title.isNotBlank(),
        onClose = onClose, onCreated = onCreated, pendingTargetId = pendingTargetId,
        create = { target, key, trace ->
            when (gateway.create(CreateTask(target, title, key, trace))) {
                CreateTaskResult.QUEUED -> OrionFormAdmission.QUEUED
                CreateTaskResult.REJECTED -> OrionFormAdmission.REJECTED
                CreateTaskResult.UNAVAILABLE -> OrionFormAdmission.UNAVAILABLE
            }
        },
        findConfirmation = { target ->
            gateway.pending().singleOrNull { it.operation == TaskOperation.CREATE && it.targetId == target }
                ?.let {
                    it.title?.let { title -> OrionFormConfirmation(it.actionId, it.version, title) }
                }
        },
        confirm = { gateway.confirm(it.id, it.version).formOutcome() },
        dismiss = { gateway.dismiss(it.id, it.version).formOutcome() },
        modifier = Modifier.testTag("orion_tasks_editor"),
    )
}

private fun TaskOperationOutcome.formOutcome(): OrionFormOutcome = when (this) {
    TaskOperationOutcome.APPLIED -> OrionFormOutcome.APPLIED
    TaskOperationOutcome.QUEUED -> OrionFormOutcome.QUEUED
    TaskOperationOutcome.REJECTED -> OrionFormOutcome.REJECTED
    TaskOperationOutcome.UNAVAILABLE -> OrionFormOutcome.UNAVAILABLE
}

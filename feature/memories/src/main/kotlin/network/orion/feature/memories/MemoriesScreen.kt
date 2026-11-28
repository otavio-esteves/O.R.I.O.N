package network.orion.feature.memories

import java.time.Instant
import network.orion.feature.home.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import network.orion.core.commands.memories.*
import network.orion.core.model.OrionMemoryOrigin
import network.orion.core.model.OrionMemoryProvenance
import network.orion.core.orchestrator.memories.*
import network.orion.core.queries.memories.*

/** User-declared personal statements only. Unsubmitted drafts remain transient. */
@Composable
fun MemoriesScreen(gateway: MemoryGateway, recoveryVersion: Instant? = null, initialContent: String = "",
    editor: Boolean = false, sourcePhrase: String? = null,
    onCloseEditor: () -> Unit = {}, onCreated: (UUID) -> Unit = {}, pendingTargetId: UUID? = null,
    archiveTools: Boolean = false, recordId: UUID? = null, onOpenRecord: ((UUID) -> Unit)? = null,
) {
    if (editor) {
        MemoryEditor(gateway, initialContent, sourcePhrase, onCloseEditor, onCreated, pendingTargetId)
        return
    }
    val searchTools = archiveTools && recordId == null
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var content by remember(initialContent) { mutableStateOf(initialContent) }
    var allowSearchIndex by remember { mutableStateOf(false) }
    var submission by remember { mutableStateOf<CreateMemory?>(null) }
    var rows by remember { mutableStateOf<List<MemorySummary>?>(null) }
    var next by remember { mutableStateOf<UUID?>(null) }
    var searchText by remember { mutableStateOf("") }
    var activeSearch by remember { mutableStateOf<String?>(null) }
    var searchNext by remember { mutableStateOf<MemorySearchCursor?>(null) }
    var correction by remember { mutableStateOf<CorrectMemory?>(null) }
    var reviewedMemory by remember { mutableStateOf<UUID?>(null) }
    var claims by remember { mutableStateOf<List<MemoryClaimSummary>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var pending by remember { mutableStateOf<List<MemoryConfirmation>>(emptyList()) }
    var activeWork by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val busy = activeWork > 0
    suspend fun reload() {
        val request = activeSearch
        if (recordId != null) {
            rows = listOfNotNull(gateway.find(recordId))
            next = null
            searchNext = null
        } else if (request == null) {
            val page = gateway.list(GetMemories())
            rows = page?.items
            next = page?.next
            searchNext = null
            if (page == null) message = "Memórias indisponíveis. Consulte o diagnóstico."
            else if (message == "Memórias indisponíveis. Consulte o diagnóstico.") message = null
        } else {
            val page = gateway.search(SearchMemories(request))
            rows = page?.takeIf { it.state == MemorySearchState.READY || it.hits.isNotEmpty() }?.hits?.map { it.memory }
            searchNext = page?.next
            next = null
            when (page?.state) {
                MemorySearchState.BUILDING -> message = "O índice de memórias está sendo preparado."
                MemorySearchState.KEY_UNAVAILABLE -> message = "A chave das memórias está indisponível."
                MemorySearchState.PREFERENCES_CHANGED -> message = "A personalização da busca mudou. Busque novamente."
                null -> message = "Busca de memórias indisponível."
                MemorySearchState.READY -> if (page.candidateLimitReached) message = "Refine a busca para ver outros resultados."
            }
        }
        pending = gateway.pending().filter { !it.operation.isConversationOperation() && (recordId == null || it.targetId == recordId) }
        reviewedMemory = null
        claims = emptyList()
        selected = selected.intersect(rows.orEmpty().map { it.memoryId }.toSet())
    }
    fun run(block: suspend () -> Unit) {
        if (activeWork > 0) return
        activeWork++
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Não foi possível concluir. Atualize para consultar o pedido." }
            finally { activeWork-- }
        }
    }
    LaunchedEffect(gateway,recoveryVersion,recordId) {
        activeWork++
        try { gateway.processPending(); reload() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "Memórias indisponíveis. Consulte o diagnóstico." }
        finally { activeWork-- }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("orion_memories"), contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text(if (!archiveTools) "Memórias" else if (recordId == null) "Buscar e selecionar memórias" else "Conteúdo e afirmações", style=MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            if (!archiveTools) Text("Guarde uma informação pessoal declarada por você. Nenhuma memória é inferida automaticamente.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!archiveTools) item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value=content,onValueChange={ if (!busy) { content=it; submission=null } },
                        label={ Text("O que você quer guardar?") },singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
                    MemoryIndexChoice(allowSearchIndex, !busy) { allowSearchIndex = it; submission = null }
                    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
                        enabled=!busy && content.isNotBlank(),onClick={
                        focus.clearFocus(); keyboard?.hide()
                        val command=submission ?: CreateMemory(UUID.randomUUID(), content, UUID.randomUUID(), UUID.randomUUID(), allowSearchIndex).also { submission=it }
                        run {
                            message=when (gateway.create(command)) {
                                CreateMemoryResult.QUEUED -> { content=""; submission=null; allowSearchIndex=false; "Falta confirmar para guardar a memória." }
                                CreateMemoryResult.REJECTED -> "Revise a informação ou atualize o pedido."
                                CreateMemoryResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente quando o app estiver pronto."
                                CreateMemoryResult.FORGOTTEN -> { content=""; submission=null; "Esta memória já foi esquecida. Um novo registro precisa de um novo pedido." }
                            }; reload()
                        }
                    }) { Text("Revisar memória") }
                }
            }
        }
        message?.let { feedback -> item { Text(feedback, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (pending.isNotEmpty()) item {
            Text("Aguardando sua confirmação", modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
        }
        items(pending,key={ "pending/${it.actionId}" }) { action ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_memory_confirmation")) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(when (action.operation) {
                        MemoryOperation.CREATE -> "Guardar esta memória pessoal?"
                        MemoryOperation.DELETE -> "Esquecer esta memória?"
                        MemoryOperation.CORRECT -> "Guardar esta correção?"
                        MemoryOperation.CONFIRM_CLAIM -> "Confirmar esta afirmação inferida?"
                        MemoryOperation.REJECT_CLAIM -> "Rejeitar esta afirmação inferida?"
                        MemoryOperation.ARCHIVE_CONVERSATION, MemoryOperation.FORGET_CONVERSATION -> error("Conversation action.")
                    }, style = MaterialTheme.typography.titleMedium)
                    action.allowSearchIndex?.let { searchable ->
                        Text(if (searchable) "Disponível na busca e no contexto do chat." else "Memória privada, fora da busca e do contexto do chat.")
                    }
                    Text(action.content ?: "Conteúdo indisponível ou pedido desatualizado. Descarte este pedido e tente novamente.")
                    if (action.operation==MemoryOperation.DELETE) Text("A informação e suas cópias de processamento serão removidas. O histórico mínimo da operação será preservado.")
                    Button(enabled=!busy && action.content!=null,onClick={ run {
                        message=when (gateway.confirm(action.actionId,action.version)) {
                            MemoryOperationOutcome.APPLIED -> when (action.operation) {
                                MemoryOperation.CREATE -> "Memória guardada."
                                MemoryOperation.DELETE -> "Memória esquecida."
                                MemoryOperation.CORRECT -> "Correção guardada."
                                MemoryOperation.CONFIRM_CLAIM -> "Afirmação confirmada."
                                MemoryOperation.REJECT_CLAIM -> "Afirmação rejeitada."
                                MemoryOperation.ARCHIVE_CONVERSATION, MemoryOperation.FORGET_CONVERSATION -> error("Conversation action.")
                            }
                            MemoryOperationOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
                            MemoryOperationOutcome.REJECTED -> "Pedido desatualizado ou confirmação expirada. Atualize e confirme novamente."
                            MemoryOperationOutcome.UNAVAILABLE -> "Não foi possível confirmar. Tente novamente."
                            MemoryOperationOutcome.FORGOTTEN -> "Esta memória já foi esquecida."
                        }; reload()
                    } }) { Text(when (action.operation) {
                        MemoryOperation.CREATE -> "Confirmar memória"
                        MemoryOperation.DELETE -> "Confirmar esquecimento"
                        MemoryOperation.CORRECT -> "Confirmar correção"
                        MemoryOperation.CONFIRM_CLAIM -> "Confirmar afirmação"
                        MemoryOperation.REJECT_CLAIM -> "Confirmar rejeição"
                        MemoryOperation.ARCHIVE_CONVERSATION, MemoryOperation.FORGET_CONVERSATION -> error("Conversation action.")
                    }) }
                    TextButton(enabled=!busy,onClick={ run {
                        message=when (gateway.dismiss(action.actionId,action.version)) {
                            MemoryOperationOutcome.APPLIED -> "Pedido descartado."
                            MemoryOperationOutcome.QUEUED -> "Descarte recebido. Atualize para consultar o resultado."
                            else -> "Não foi possível descartar o pedido."
                        }; reload()
                    } }) { Text("Descartar pedido") }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (recordId != null) "Memória selecionada" else if (activeSearch == null) "Memórias guardadas" else "Resultados da busca",
                    modifier = Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = !busy, onClick = { run { gateway.processPending(); reload() } }) { Text("Atualizar") }
            }
        }
        if (recordId == null) item {
            OutlinedTextField(value = searchText, onValueChange = { searchText = it.take(256) },
                label = { Text("Buscar memórias") }, singleLine = true, enabled = !busy,
                trailingIcon = {
                    TextButton(enabled = !busy && searchText.isNotBlank(), onClick = {
                        val query = searchText
                        if (runCatching { SearchMemories(query) }.isFailure) message = "Digite termos válidos para a busca."
                        else run { activeSearch = query; message = null; reload() }
                    }) { Text("Buscar") }
                }, modifier = Modifier.fillMaxWidth())
            if (activeSearch != null) TextButton(enabled = !busy, onClick = {
                run { activeSearch = null; searchText = ""; message = null; reload() }
            }) { Text("Limpar busca") }
        }
        if (selected.isNotEmpty()) item {
            TextButton(enabled = !busy, onClick = { run {
                val targets = rows.orEmpty().filter { it.memoryId in selected }
                val queued = targets.count { row ->
                    gateway.change(ForgetMemory(row.memoryId, row.version, UUID.randomUUID(), UUID.randomUUID())) == MemoryStatusResult.QUEUED
                }
                message = when (queued) {
                    0 -> "Nenhum pedido de esquecimento recebido."
                    1 -> "Falta confirmar o esquecimento de uma memória."
                    else -> "Falta confirmar o esquecimento de $queued memórias, uma por vez."
                }
                selected = emptySet()
                reload()
            } }) { Text(if (selected.size == 1) "Revisar esquecimento de 1 memória" else "Revisar esquecimento de ${selected.size} memórias") }
        }
        if (rows?.isEmpty() == true && !busy) item {
            Text(if (recordId != null) "Esta memória já não está disponível." else if (activeSearch == null) "Você ainda não guardou nenhuma memória." else "Nenhuma memória encontrada para essa busca.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows.orEmpty(),key={ "memory/${it.memoryId}" }) { memory ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_memory_row")) {
                Column(Modifier.padding(16.dp)) {
                    Text(memory.content ?: "Conteúdo da memória indisponível", style = MaterialTheme.typography.titleMedium)
                    network.orion.feature.home.OrionCreatedAt(memory.createdAt, "Criada em")
                    Text("${memory.provenance.description()} · ${memory.state.label()}", style = MaterialTheme.typography.bodySmall)
                    memory.details?.source?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    val readable = memory.contentState == MemoryContentState.READABLE
                    if (memory.state != MemoryState.DELETED && readable) {
                        if (recordId == null) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(checked = memory.memoryId in selected,
                                enabled = !busy && (selected.size < 10 || memory.memoryId in selected),
                                onCheckedChange = { checked ->
                                    selected = if (checked) selected + memory.memoryId else selected - memory.memoryId
                                })
                            Text("Selecionar para esquecimento")
                        }
                        if (searchTools && onOpenRecord != null) {
                            TextButton(enabled = !busy, onClick = { onOpenRecord(memory.memoryId) }) { Text("Ver memória") }
                        }
                        if (!searchTools) TextButton(enabled = !busy, onClick = { run {
                            message = gateway.change(ForgetMemory(memory.memoryId, memory.version, UUID.randomUUID(),
                                UUID.randomUUID())).feedback("Falta confirmar o esquecimento.")
                            reload()
                        } }) { Text("Esquecer memória") }
                        if (!searchTools) TextButton(enabled = !busy, onClick = { run {
                            val result = gateway.claims(GetMemoryClaims(memory.memoryId, memory.version))
                            if (result == null) message = "Afirmações indisponíveis. Atualize a memória."
                            else { reviewedMemory = memory.memoryId; claims = result }
                        } }) { Text("Ver afirmações") }
                    }
                    if (!searchTools && memory.state == MemoryState.ACTIVE && readable && correction?.memoryId != memory.memoryId) {
                        TextButton(enabled = !busy, onClick = {
                            correction = CorrectMemory(memory.memoryId, memory.version, UUID.randomUUID(), UUID.randomUUID(),
                                UUID.randomUUID(), checkNotNull(memory.content))
                        }) { Text("Corrigir memória") }
                    }
                    val draft = correction?.takeIf { it.memoryId == memory.memoryId }
                    if (draft != null) {
                        OutlinedTextField(value = draft.content, onValueChange = { value ->
                            correction = draft.copy(idempotencyKey = UUID.randomUUID(), content = value)
                        }, label = { Text("Correção") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                        MemoryIndexChoice(draft.allowSearchIndex, !busy) { allowed ->
                            correction = draft.copy(idempotencyKey = UUID.randomUUID(), allowSearchIndex = allowed)
                        }
                        Row {
                            TextButton(enabled = !busy && draft.content.isNotBlank(), onClick = { run {
                                val result = gateway.change(draft)
                                message = result.feedback("Falta confirmar a correção.")
                                if (result == MemoryStatusResult.QUEUED) correction = null
                                reload()
                            } }) { Text("Revisar correção") }
                            TextButton(enabled = !busy, onClick = { correction = null }) { Text("Cancelar") }
                        }
                    }
                    if (reviewedMemory == memory.memoryId) {
                        if (claims.isEmpty()) Text("Nenhuma afirmação registrada.")
                        for (claim in claims) {
                            Text(claim.statement ?: "Afirmação indisponível")
                            Text("${claim.provenance.description()} · ${claim.state.label()}", style = MaterialTheme.typography.bodySmall)
                            if (claim.canReview) Row {
                                for ((decision, label) in listOf(MemoryClaimDecision.CONFIRM to "Confirmar", MemoryClaimDecision.REJECT to "Rejeitar")) {
                                    TextButton(enabled = !busy, onClick = { run {
                                        val request = ReviewMemoryClaim(memory.memoryId, memory.version, UUID.randomUUID(), UUID.randomUUID(),
                                            claim.claimId, claim.version, decision)
                                        message = gateway.change(request).feedback("Falta confirmar a revisão da afirmação.")
                                        reload()
                                    } }) { Text(label) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (next!=null) item { TextButton(enabled=!busy,onClick={ run {
            val page=gateway.list(GetMemories(next))
            if (page==null) message="Não foi possível carregar mais memórias."
            else { rows=rows.orEmpty()+page.items; next=page.next }
        } }) { Text("Carregar mais memórias") } }
        if (searchNext != null) item {
            TextButton(enabled = !busy, onClick = { run {
                val query = checkNotNull(activeSearch)
                val page = gateway.search(SearchMemories(query, after = searchNext))
                if (page?.state == MemorySearchState.PREFERENCES_CHANGED) {
                    reload()
                } else if (page == null || page.state != MemorySearchState.READY) {
                    message = "Não foi possível carregar mais resultados."
                }
                else {
                    rows = (rows.orEmpty() + page.hits.map { it.memory }).distinctBy { it.memoryId }
                    searchNext = page.next
                }
            } }) { Text("Carregar mais resultados") }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

private fun OrionMemoryProvenance.description(): String {
    val originLabel = when (origin) {
        OrionMemoryOrigin.USER_DECLARED -> "Declarada por você"
        OrionMemoryOrigin.SYSTEM_OBSERVED -> "Observada"
        OrionMemoryOrigin.SYSTEM_DERIVED -> "Derivada"
        OrionMemoryOrigin.LLM_INFERRED -> if (userConfirmed) "Inferida, confirmada por você" else "Inferida, aguardando revisão"
        OrionMemoryOrigin.IMPORTED -> "Importada"
        OrionMemoryOrigin.EXTERNAL_SOURCE -> "Fonte externa"
    }
    return "$originLabel · Confiança ${kotlin.math.round(confidence * 100).toInt()}%"
}

private fun MemoryState.label(): String = when (this) {
    MemoryState.ACTIVE -> "Vigente"
    MemoryState.CANDIDATE -> "Candidata"
    MemoryState.SUPERSEDED -> "Substituída"
    MemoryState.EXPIRED -> "Expirada"
    MemoryState.REJECTED -> "Rejeitada"
    MemoryState.ARCHIVED -> "Arquivada"
    MemoryState.DELETED -> "Excluída"
}

private fun MemoryStatusResult.feedback(queued: String): String = when (this) {
    MemoryStatusResult.QUEUED -> queued
    MemoryStatusResult.REJECTED -> "A memória mudou. Atualize e tente novamente."
    MemoryStatusResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente."
}

@Composable
private fun MemoryIndexChoice(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = onChange)
        Text("Permitir busca e uso no contexto do chat")
    }
}

@Composable
private fun MemoryEditor(gateway: MemoryGateway, initialContent: String, sourcePhrase: String?,
    onClose: () -> Unit, onCreated: (UUID) -> Unit, pendingTargetId: UUID?) {
    var content by remember(initialContent) { mutableStateOf(initialContent) }
    var index by remember { mutableStateOf(false) }
    OrionCommandForm("memória", "Guardar memória", "O que guardar", content, { content = it }, sourcePhrase,
        valid = content.isNotBlank(),
        onClose = onClose, onCreated = onCreated, pendingTargetId = pendingTargetId,
        invalidMessage = "Escreva o que você quer guardar.",
        lines = 5,
        afterSubject = {
            Spacer(Modifier.height(8.dp))
            MemoryIndexChoice(index, true) { index = it }
        },
        create = { target, key, trace ->
            when (gateway.create(CreateMemory(target, content, key, trace, index))) {
                CreateMemoryResult.QUEUED -> OrionFormAdmission.QUEUED
                CreateMemoryResult.REJECTED, CreateMemoryResult.FORGOTTEN -> OrionFormAdmission.REJECTED
                CreateMemoryResult.UNAVAILABLE -> OrionFormAdmission.UNAVAILABLE
            }
        },
        findConfirmation = { target ->
            gateway.pending().singleOrNull { it.operation == MemoryOperation.CREATE && it.targetId == target }
                ?.let {
                    val value = it.content ?: return@let null
                    val indexing = if (it.allowSearchIndex == true) "Com busca e uso no contexto do chat." else "Sem busca e uso no contexto do chat."
                    OrionFormConfirmation(it.actionId, it.version, "$value\n$indexing")
                }
        },
        confirm = { gateway.confirm(it.id, it.version).formOutcome() },
        dismiss = { gateway.dismiss(it.id, it.version).formOutcome() },
        modifier = Modifier.testTag("orion_memories_editor"),
    )
}

private fun MemoryOperationOutcome.formOutcome(): OrionFormOutcome = when (this) {
    MemoryOperationOutcome.APPLIED -> OrionFormOutcome.APPLIED
    MemoryOperationOutcome.QUEUED -> OrionFormOutcome.QUEUED
    MemoryOperationOutcome.REJECTED, MemoryOperationOutcome.FORGOTTEN -> OrionFormOutcome.REJECTED
    MemoryOperationOutcome.UNAVAILABLE -> OrionFormOutcome.UNAVAILABLE
}

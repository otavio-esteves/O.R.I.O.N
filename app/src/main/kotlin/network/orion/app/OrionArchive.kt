package network.orion.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import network.orion.core.model.Sensitivity
import network.orion.core.orchestrator.memories.*
import network.orion.core.orchestrator.reminders.*
import network.orion.core.commands.reminders.*
import network.orion.core.commands.memories.*
import androidx.lifecycle.repeatOnLifecycle
import network.orion.core.commands.tasks.*
import network.orion.core.commands.timers.*
import network.orion.core.orchestrator.tasks.*
import network.orion.core.orchestrator.timers.*
import network.orion.core.queries.memories.GetMemories
import network.orion.core.queries.OrionRecordCursor
import network.orion.core.queries.reminders.*
import network.orion.core.queries.tasks.*
import network.orion.core.queries.timers.*
import network.orion.feature.home.OrionTextStyle
import network.orion.feature.home.OrionPageHeading
import network.orion.feature.home.OrionConfirmationBranch
import network.orion.feature.home.OrionHomeEntry

internal class OrionArchiveRecord(
    val entry: OrionHomeEntry,
    val info: String? = null,
    val checked: Boolean? = null,
    val taskVersion: Long? = null,
    val timerVersion: Long? = null,
    val memoryVersion: Long? = null,
    val reminderVersion: Long? = null,
    val conversationVersion: Long? = null,
    val remainingMillis: Long? = null,
    val clockBasis: TimerClockBasis? = null,
    val reminderTime: java.time.ZonedDateTime? = null,
) {
    val observed = kotlin.time.TimeSource.Monotonic.markNow()
}
internal class ArchiveReview(
    val section: String, val actionId: UUID, val version: Long, val createTarget: UUID?,
    val operation: String, val preview: String?, val searchConsent: Boolean? = null,
    val createdAt: Instant? = null,
) {
    val caption get() = if (section == "Memórias") operation else preview ?: operation
}

internal suspend fun readArchiveReviews(tasks: TaskGateway, timers: TimerGateway, memories: MemoryGateway,
    reminders: ReminderGateway): List<ArchiveReview> =
    orderedArchiveReviews(reminders.pending(), tasks.pending(), timers.pending(), memories.pending())

internal fun orderedArchiveReviews(reminders: List<ReminderConfirmation>, tasks: List<TaskConfirmation>,
    timers: List<TimerConfirmation>, memories: List<MemoryConfirmation>): List<ArchiveReview> = buildList {
    for (item in reminders) add(ArchiveReview("Lembretes", item.actionId, item.version,
        item.targetId.takeIf { item.operation == ReminderOperation.CREATE }, when (item.operation) {
            ReminderOperation.CREATE -> "Criar lembrete"; ReminderOperation.SNOOZE -> "Adiar lembrete"; ReminderOperation.CANCEL -> "Cancelar lembrete"
        }, item.title, createdAt = item.createdAt))
    for (item in tasks) add(ArchiveReview("Tarefas", item.actionId, item.version,
        item.targetId.takeIf { item.operation == TaskOperation.CREATE }, when (item.operation) {
            TaskOperation.CREATE -> "Criar tarefa"; TaskOperation.COMPLETE -> "Concluir tarefa"; TaskOperation.CANCEL -> "Cancelar tarefa"
        }, item.title, createdAt = item.createdAt))
    for (item in timers) add(ArchiveReview("Timers", item.actionId, item.version,
        item.targetId.takeIf { item.operation == TimerOperation.CREATE },
        if (item.operation == TimerOperation.CREATE) "Criar timer" else "Cancelar timer", item.title, createdAt = item.createdAt))
    for (item in memories) {
        val operation = when (item.operation) {
            MemoryOperation.CREATE -> "Guardar memória"; MemoryOperation.CORRECT -> "Corrigir memória"
            MemoryOperation.DELETE -> "Esquecer memória"; MemoryOperation.CONFIRM_CLAIM -> "Confirmar afirmação"
            MemoryOperation.REJECT_CLAIM -> "Rejeitar afirmação"
            MemoryOperation.ARCHIVE_CONVERSATION, MemoryOperation.FORGET_CONVERSATION -> continue
        }
        add(ArchiveReview("Memórias", item.actionId, item.version,
            item.targetId.takeIf { item.operation == MemoryOperation.CREATE }, operation, item.content, item.allowSearchIndex, item.createdAt))
    }
}.sortedWith(compareByDescending<ArchiveReview> { it.createdAt }.thenBy { it.actionId.toString() })

internal suspend fun decideArchiveReview(request: ArchiveReview, confirm: Boolean,
    tasks: TaskGateway, timers: TimerGateway, memories: MemoryGateway, reminders: ReminderGateway): String {
    val id = request.actionId
    val version = request.version
    val result = when (request.section) {
        "Lembretes" -> (if (confirm) reminders.confirm(id, version) else reminders.dismiss(id, version)).archiveOutcome()
        "Tarefas" -> (if (confirm) tasks.confirm(id, version) else tasks.dismiss(id, version)).archiveOutcome()
        "Timers" -> (if (confirm) timers.confirm(id, version) else timers.dismiss(id, version)).archiveOutcome()
        "Memórias" -> (if (confirm) memories.confirm(id, version) else memories.dismiss(id, version)).archiveOutcome()
        else -> error("Categoria de pedido desconhecida")
    }
    return when (result) {
        ArchiveOutcome.APPLIED -> if (confirm) "Alteração concluída." else "Pedido descartado."
        ArchiveOutcome.QUEUED -> "Pedido recebido. Aguardando o resultado."
        ArchiveOutcome.REJECTED -> "O pedido mudou. Confira o estado atual."
        ArchiveOutcome.UNAVAILABLE -> "O pedido está indisponível agora."
        ArchiveOutcome.FORGOTTEN -> "Esta memória já foi esquecida."
    }
}

internal class OrionArchivePage(val records: List<OrionArchiveRecord>, val unavailable: List<String>,
    private val pending: Set<String> = emptySet()) {
    fun isLoaded(tab: String) = when (tab) {
        "Tudo" -> pending.isEmpty()
        "Chat" -> "Conversas" !in pending
        else -> tab !in pending
    }
}

internal val archiveOrder = compareByDescending<OrionArchiveRecord> { it.entry.createdAt }
    .thenBy { it.entry.destination }.thenBy { it.entry.id }

private val localStamp = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm", Locale.forLanguageTag("pt-BR"))
private fun stamp(entry: OrionHomeEntry) = entry.createdAt?.atZone(ZoneId.systemDefault())?.format(localStamp)

internal suspend fun readOrionArchiveSection(sectionName: String, tasks: TaskGateway, timers: TimerGateway,
    memories: MemoryGateway, reminders: ReminderGateway): OrionArchivePage = withContext(Dispatchers.IO) {
    val records = ArrayList<OrionArchiveRecord>()
    val unavailable = ArrayList<String>()
    suspend fun collect(section: String, read: suspend (OrionRecordCursor?) -> Pair<List<OrionArchiveRecord>, OrionRecordCursor?>?) {
        if (section != sectionName) return
        var cursor: OrionRecordCursor? = null
        val seen = mutableSetOf<OrionRecordCursor>()
        do {
            val page = try {
                read(cursor)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (_: Exception) {
                null
            }
            if (page == null) { unavailable.add(section); break }
            records.addAll(page.first)
            cursor = page.second
            if (cursor != null && !seen.add(cursor)) { unavailable.add(section); break }
        } while (cursor != null)
    }
    collect("Tarefas") { cursor -> tasks.list(GetTasks(cursor, 100))?.let { page ->
        page.items.map { item ->
            val status = when (item.state) { TaskState.OPEN -> "Em aberto"; TaskState.COMPLETED -> "Concluída"; TaskState.CANCELLED -> "Cancelada" }
            OrionArchiveRecord(OrionHomeEntry(item.taskId.toString(), "Tarefas", item.title ?: "Tarefa indisponível",
                "Tarefa · $status", item.createdAt), checked = item.state == TaskState.COMPLETED,
                taskVersion = item.version.takeIf { item.state == TaskState.OPEN && item.title != null })
        } to page.next
    } }
    collect("Lembretes") { cursor -> reminders.list(GetReminders(cursor, 100))?.let { page ->
        page.items.map { item ->
            val status = when (item.state) { ReminderState.PENDING -> "Pendente"; ReminderState.FIRED -> "Disparado"; ReminderState.CANCELLED -> "Cancelado" }
            OrionArchiveRecord(OrionHomeEntry(item.reminderId.toString(), "Lembretes", item.title ?: "Lembrete indisponível",
                "Lembrete · $status", item.createdAt), item.scheduledAt.atZone(ZoneId.of(item.zoneId)).format(localStamp),
                reminderTime = item.scheduledAt.atZone(ZoneId.of(item.zoneId)),
                reminderVersion = item.version.takeIf { item.state == ReminderState.PENDING && item.title != null })
        } to page.next
    } }
    collect("Timers") { cursor -> timers.list(GetTimers(cursor, 100))?.let { page ->
        page.items.map { item ->
            val status = when (item.state) { TimerState.ACTIVE -> "Em andamento"; TimerState.ELAPSED -> "Encerrado"; TimerState.CANCELLED -> "Cancelado" }
            val seconds = item.durationMillis / 1000
            val duration = when { seconds % 3600 == 0L -> "${seconds / 3600} h"; seconds % 60 == 0L -> "${seconds / 60} min"; else -> "$seconds s" }
            OrionArchiveRecord(OrionHomeEntry(item.timerId.toString(), "Timers", item.title ?: "Timer indisponível",
                "Timer · $status", item.createdAt), "Duração · $duration",
                timerVersion = item.version.takeIf { item.state != TimerState.CANCELLED && item.title != null },
                clockBasis = item.clockBasis, remainingMillis = item.remainingMillis.takeIf { item.state != TimerState.CANCELLED })
        } to page.next
    } }
    collect("Memórias") { cursor -> memories.list(GetMemories(cursor, 100))?.let { page ->
        page.items.map { item ->
            val title = when (item.provenance.sensitivity) {
                Sensitivity.SECRET, Sensitivity.SENSITIVE -> "Memória privada"
                else -> item.content?.take(180) ?: "Memória indisponível"
            }
            OrionArchiveRecord(OrionHomeEntry(item.memoryId.toString(), "Memórias", title, "Memória", item.createdAt),
                memoryVersion = item.version.takeIf { item.content != null && item.provenance.sensitivity !in setOf(Sensitivity.SECRET, Sensitivity.SENSITIVE) })
        } to page.next
    } }
    collect("Conversas") { memories.archives()?.map {
        OrionArchiveRecord(OrionHomeEntry(it.id.toString(), "Chat", "Conversa guardada", "Conversa", it.createdAt),
            conversationVersion = it.version)
    }?.let { it to null } }
    OrionArchivePage(records, unavailable)
}

internal val archiveSections = listOf("Tudo", "Lembretes", "Tarefas", "Memórias", "Timers")
internal val archiveCreateLabels = mapOf("Tudo" to "Escrever um pedido", "Tarefas" to "Criar tarefa",
    "Lembretes" to "Criar lembrete", "Memórias" to "Guardar memória", "Timers" to "Criar timer")
private val emptyLabels = mapOf("Tudo" to "Seus pedidos confirmados aparecem aqui.", "Tarefas" to "Nenhuma tarefa por aqui.",
    "Lembretes" to "Nenhum lembrete na agenda.", "Memórias" to "Nenhuma memória guardada.", "Timers" to "Nenhum timer criado.")

private fun sectionIcon(section: String) = when (section) {
    "Tarefas" -> network.orion.feature.home.R.drawable.orion_tasks
    "Lembretes" -> network.orion.feature.home.R.drawable.orion_reminders
    "Timers" -> network.orion.feature.home.R.drawable.orion_timers
    "Memórias" -> network.orion.feature.home.R.drawable.orion_memories
    else -> network.orion.feature.home.R.drawable.orion_chat
}

@Composable
internal fun FileAction(label: String, icon: Int, onClick: () -> Unit, enabled: Boolean = true,
    primary: Boolean = false, danger: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val ink = when { danger -> colors.onErrorContainer
        primary -> colors.onPrimary; else -> colors.onSurface }
    val fill = when { danger -> colors.errorContainer
        primary -> colors.primary; else -> colors.surface }
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 44.dp),
        shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp,
            if (danger) (if (dark) Color(0xFF77554F) else Color(0xFFD2AEA6)) else if (primary) fill else colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = ink, containerColor = fill),
        contentPadding = PaddingValues(horizontal = if (icon == R.drawable.orion_add) 14.dp else 15.dp, vertical = 6.dp)) {
        Icon(painterResource(icon), null, Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text(label, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ArchiveTabs(selected: String, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = androidx.compose.ui.platform.LocalDensity.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val width = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val style = OrionTextStyle(if (width <= 350) 12f else 13f, 500, 17f)
    val side = if (width <= 350) 3.dp else (width * .01f).dp.coerceIn(3.dp, 8.dp)
    val base = remember(measurer, density, style, side) { archiveSections.map {
        with(density) { measurer.measure(it, style).size.width.toDp() } + (side + 1.dp) * 2
    } }
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(10.dp))
        .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp)).padding(4.dp)) {
        val bonus = ((maxWidth - base.fold(0.dp) { a, b -> a + b } - (archiveSections.size - 1).dp) / archiveSections.size).coerceAtLeast(0.dp)
        val selectedIndex = archiveSections.indexOf(selected).coerceAtLeast(0)
        val start = base.take(selectedIndex).fold(0.dp) { x, width -> x + width + bonus + 1.dp }
        val left = animateDpAsState(start, tween(170), label = "Posição da aba")
        val width = animateDpAsState(base[selectedIndex] + bonus, tween(170), label = "Largura da aba")
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().drawWithCache {
            val corner = CornerRadius(6.dp.toPx())
            val stroke = Stroke(1.dp.toPx())
            val inset = stroke.width * .5f
            onDrawBehind {
                val w = width.value.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) left.value.toPx() else size.width - left.value.toPx() - w
                drawRoundRect(colors.background, Offset(x, 0f), Size(w, size.height), corner)
                drawRoundRect(colors.outline, Offset(x + inset, inset), Size(w - stroke.width, size.height - stroke.width), corner, style = stroke)
            }
        }, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            for ((i, name) in archiveSections.withIndex()) {
                val active = name == selected
                val shape = RoundedCornerShape(6.dp)
                Box(Modifier.width(base[i] + bonus).clip(shape)
                    .selectable(active, role = Role.Tab) { onSelect(name) }.heightIn(min = 42.dp),
                    contentAlignment = Alignment.Center) {
                    Text(name, style = style, maxLines = 1, softWrap = false, color = if (active) colors.onSurface else colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun OrionArchiveScreen(page: OrionArchivePage?, open: (String) -> Unit,
    select: (OrionHomeEntry) -> Unit, complete: (OrionArchiveRecord) -> Unit,
    tab: String = "Tudo", onTab: (String) -> Unit = {}, create: (String) -> Unit = open,
    pending: List<ArchiveReview> = emptyList(), onReview: (ArchiveReview) -> Unit = { open(it.section) }, choice: TaskConfirmation? = null, resolving: Boolean = false,
    resolve: (TaskConfirmation, Boolean) -> Unit = { _, _ -> }, refresh: () -> Unit = {},
    selectedReview: ArchiveReview? = null, decideReview: (ArchiveReview, Boolean) -> Unit = { _, _ -> },
    reviewsUnavailable: Boolean = false) {
    var tools by remember { mutableStateOf(false) }
    var count by rememberSaveable(tab) { mutableIntStateOf(40) }
    val colors = MaterialTheme.colorScheme
    val filtered = remember(page, tab) {
        val rows = page?.records.orEmpty()
        if (tab == "Tudo") rows else rows.filter { it.entry.destination == tab }
    }
    val review = remember(pending, tab) { pending.filter { tab == "Tudo" || it.section == tab } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("orion_archive")) {
            item(key = "categorias") {
                Spacer(Modifier.height(26.dp))
                OrionPageHeading("Arquivo")
                Spacer(Modifier.height(18.dp))
                ArchiveTabs(tab, onTab)
            }
            stickyHeader(key = "acoes") {
                FlowRow(Modifier.fillMaxWidth().background(colors.background).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FileAction(archiveCreateLabels.getValue(tab), R.drawable.orion_add,
                        { if (tab == "Tudo") open("Chat") else create(tab) }, primary = true)
                    when (tab) {
                        "Memórias" -> FileAction("Buscar e selecionar", sectionIcon(tab), { open("ferramentas/Memórias") })
                        "Lembretes" -> FileAction("Alertas e sugestões", sectionIcon(tab), { open("ferramentas/Lembretes") })
                    }
                }
            }
            if (reviewsUnavailable) item {
                Text("Pedidos para revisar indisponíveis.", style = MaterialTheme.typography.bodySmall)
            }
            if (review.isNotEmpty()) {
                item { Text("Para revisar", Modifier.padding(top = 26.dp, bottom = 9.dp), fontSize = 13.sp, color = colors.onSurfaceVariant) }
                items(review, key = { "pedido/" + it.actionId }) { request ->
                    Row(Modifier.fillMaxWidth().clickable { onReview(request) }.heightIn(min = 61.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(network.orion.feature.home.R.drawable.orion_write), null, Modifier.size(19.dp), tint = colors.tertiary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(request.caption, fontSize = 15.sp, fontWeight = FontWeight(550), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (request.preview == null || request.section == "Memórias") request.section + " · Para revisar" else request.operation, fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                        Icon(painterResource(network.orion.feature.home.R.drawable.orion_next), null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                    }
                    if (selectedReview === request) {
                        Column(Modifier.fillMaxWidth().padding(start = 31.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(request.preview ?: "Conteúdo indisponível. Este pedido pode ser descartado.")
                            request.searchConsent?.let {
                                Text(if (it) "Disponível na busca e no contexto do chat." else "Fora da busca e do contexto do chat.")
                            }
                            if (request.operation == "Esquecer memória") Text("O conteúdo e as cópias de processamento serão removidos.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                FileAction("Confirmar", network.orion.feature.home.R.drawable.orion_proto_check,
                                    { decideReview(request, true) }, enabled = request.preview != null && !resolving, primary = true)
                                FileAction("Descartar pedido", network.orion.feature.home.R.drawable.orion_close,
                                    { decideReview(request, false) }, enabled = !resolving)
                            }
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                }
            }
            if (page != null) {
                if (page.unavailable.isNotEmpty()) item { Text("Indisponível agora · "+page.unavailable.joinToString(), style = MaterialTheme.typography.bodySmall) }
                if (filtered.isEmpty() && page.isLoaded(tab) && (page.unavailable.isEmpty() || tab != "Tudo" && tab !in page.unavailable)) item {
                    Text(emptyLabels.getValue(tab), Modifier.padding(top = 25.dp, bottom = 10.dp),
                        style = OrionTextStyle(15f, 400, 22.5f), color = colors.onSurfaceVariant)
                } else if (filtered.isNotEmpty()) item {
                    Text(if (tab == "Tudo") "Confirmados" else tab, Modifier.padding(top = 26.dp, bottom = 9.dp),
                        fontSize = 13.sp, fontWeight = FontWeight(550), color = colors.onSurfaceVariant)
                }
                items(filtered.take(count), key = { it.entry.destination + it.entry.id }) { record ->
                    val entry = record.entry
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { select(entry) }.heightIn(min = 61.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (record.checked != null) ArchiveTaskToggle(record.checked, record.taskVersion != null && !resolving, entry.title,
                            compact = tab == "Tudo") { complete(record) }
                        else {
                            Icon(painterResource(sectionIcon(entry.destination)), null, Modifier.size(19.dp), tint = colors.tertiary)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            Text(entry.title, fontSize = 15.sp, lineHeight = 20.25.sp, fontWeight = FontWeight(550),
                                textDecoration = if (record.checked == true) TextDecoration.LineThrough else null)
                            Spacer(Modifier.height(3.dp))
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                ArchiveStatus(record)
                                stamp(entry)?.let { Text(it, fontSize = 11.sp, lineHeight = 16.8.sp, color = colors.onSurfaceVariant) }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Icon(painterResource(network.orion.feature.home.R.drawable.orion_next), null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                    }
                    if (choice != null && choice.targetId.toString() == entry.id && record.checked == false) {
                        OrionConfirmationBranch({ resolve(choice, false) }, { resolve(choice, true) }, !resolving,
                            confirmDescription = "Confirmar conclusão")
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                }
                if (count < filtered.size) item { TextButton(onClick = { count += 40 }) { Text("Ver mais") } }
            }
            item {
                Spacer(Modifier.height(16.dp))
                val description = when (tab) {
                    "Timers" -> "Contagem local. Alertas em segundo plano ainda não estão disponíveis."
                    "Lembretes" -> "Lembretes ficam salvos. Abra um lembrete para autorizar um aviso falado ou uma notificação."
                    "Memórias" -> "Guarde uma informação pessoal declarada por você. Nenhuma memória é inferida automaticamente."
                    else -> null
                }
                if (description != null) Text(description, Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Registros guardados neste aparelho.", Modifier.weight(1f), fontSize = 11.sp, color = colors.onSurfaceVariant)
            Box {
                OutlinedButton(onClick = { tools = true }, shape = MaterialTheme.shapes.small,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Recursos" },
                    border = BorderStroke(1.dp, colors.outline),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface),
                    contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(painterResource(network.orion.feature.home.R.drawable.orion_menu), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Recursos", style = OrionTextStyle(14f, 500, 18f))
                }
                DropdownMenu(expanded = tools, onDismissRequest = { tools = false }, shape = MaterialTheme.shapes.medium,
                    containerColor = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
                    DropdownMenuItem(text = { Text("Atualizar arquivo") }, onClick = { tools = false; refresh() })
                    HorizontalDivider(color = colors.outlineVariant)
                    for ((name, icon) in listOf(
                        "Notificações" to network.orion.feature.home.R.drawable.orion_notifications,
                        "Dispositivo" to network.orion.feature.home.R.drawable.orion_device,
                        "Atividade" to network.orion.feature.home.R.drawable.orion_activity,
                        "Diagnóstico" to network.orion.feature.home.R.drawable.orion_diagnostics,
                    )) {
                        DropdownMenuItem(text = { Text(name) },
                            leadingIcon = { Icon(painterResource(icon), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant) },
                            onClick = { tools = false; open(name) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveStatus(record: OrionArchiveRecord) {
    val status = record.entry.label.substringAfter(" · ")
    val seconds = if (record.entry.destination == "Timers") archiveTimerSeconds(record) else null
    val text = when {
        seconds == null -> status
        seconds == 0L -> "Encerrado · 00:00"
        else -> "$status · ${archiveCountdown(seconds)}"
    }
    Text(text, style = MaterialTheme.typography.bodySmall, fontSize = 12.sp, lineHeight = 16.8.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ArchiveTaskToggle(checked: Boolean, enabled: Boolean, title: String, compact: Boolean = true, onRequest: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
    val outline = when {
        checked -> colors.primary
        enabled -> colors.onSurfaceVariant
        else -> colors.outlineVariant
    }
    Box(Modifier.size(48.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onRequest() })
        .semantics { contentDescription = title }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(if (compact) 16.dp else 22.dp).testTag("orion_archive_task_mark")
            .background(if (checked) colors.primary else colors.surface, shape)
            .border(1.25.dp, outline, shape)) {
            if (checked) {
                val tick = Path().apply {
                    moveTo(size.width * .23f, size.height * .51f)
                    lineTo(size.width * .43f, size.height * .71f)
                    lineTo(size.width * .78f, size.height * .32f)
                }
                drawPath(tick, colors.onPrimary, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private enum class ArchiveOperation(val success: String) {
    COMPLETE("Tarefa concluída."),
    CANCEL_TASK("Tarefa cancelada."),
    CANCEL_TIMER("Timer cancelado."),
    CANCEL_REMINDER("Lembrete cancelado."),
    FORGET_MEMORY("Memória esquecida."),
}

private class ArchiveRequest(val actionId: UUID, val version: Long, val operation: ArchiveOperation, val preview: String?) {
    override fun toString() = "ArchiveRequest(<redacted>)"
}
private enum class ArchiveOutcome { APPLIED, QUEUED, REJECTED, UNAVAILABLE, FORGOTTEN }

private fun TaskOperationOutcome.archiveOutcome() = when (this) {
    TaskOperationOutcome.APPLIED -> ArchiveOutcome.APPLIED
    TaskOperationOutcome.QUEUED -> ArchiveOutcome.QUEUED
    TaskOperationOutcome.REJECTED -> ArchiveOutcome.REJECTED
    TaskOperationOutcome.UNAVAILABLE -> ArchiveOutcome.UNAVAILABLE
}
private fun TimerOperationOutcome.archiveOutcome() = when (this) {
    TimerOperationOutcome.APPLIED -> ArchiveOutcome.APPLIED
    TimerOperationOutcome.QUEUED -> ArchiveOutcome.QUEUED
    TimerOperationOutcome.REJECTED -> ArchiveOutcome.REJECTED
    TimerOperationOutcome.UNAVAILABLE -> ArchiveOutcome.UNAVAILABLE
}
private fun ReminderOperationOutcome.archiveOutcome() = when (this) {
    ReminderOperationOutcome.APPLIED -> ArchiveOutcome.APPLIED
    ReminderOperationOutcome.QUEUED -> ArchiveOutcome.QUEUED
    ReminderOperationOutcome.REJECTED -> ArchiveOutcome.REJECTED
    ReminderOperationOutcome.UNAVAILABLE -> ArchiveOutcome.UNAVAILABLE
}
private fun MemoryOperationOutcome.archiveOutcome() = when (this) {
    MemoryOperationOutcome.APPLIED -> ArchiveOutcome.APPLIED
    MemoryOperationOutcome.FORGOTTEN -> ArchiveOutcome.FORGOTTEN
    MemoryOperationOutcome.QUEUED -> ArchiveOutcome.QUEUED
    MemoryOperationOutcome.REJECTED -> ArchiveOutcome.REJECTED
    MemoryOperationOutcome.UNAVAILABLE -> ArchiveOutcome.UNAVAILABLE
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrionArchiveDetail(record: OrionArchiveRecord?, loading: Boolean, open: (String) -> Unit,
    home: () -> Unit, tasks: TaskGateway, timers: TimerGateway, reminders: ReminderGateway, memories: MemoryGateway,
    refresh: suspend () -> Unit, receipt: String? = null, sourcePhrase: String? = null, today: java.time.LocalDate? = null) {
    if (record == null) {
        Column {
            Spacer(Modifier.height(26.dp))
            OrionPageHeading(if (loading) "Registro" else "Registro indisponível")
            Spacer(Modifier.height(18.dp))
            FileAction("Ver arquivo", network.orion.feature.home.R.drawable.orion_archive, { open("Arquivo") })
        }
        return
    }
    key(record.entry.id, record.entry.destination) {
        val entry = record.entry
        val id = remember(entry.id) { UUID.fromString(entry.id) }
        val scope = rememberCoroutineScope()
        val colors = MaterialTheme.colorScheme
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        var bound by remember { mutableStateOf<ArchiveRequest?>(null) }
        var awaiting by remember { mutableStateOf<ArchiveOperation?>(null) }
        var decisionQueued by remember { mutableStateOf(false) }
        val destructive = when {
            record.timerVersion != null -> ArchiveOperation.CANCEL_TIMER
            record.taskVersion != null -> ArchiveOperation.CANCEL_TASK
            record.reminderVersion != null -> ArchiveOperation.CANCEL_REMINDER
            record.memoryVersion != null -> ArchiveOperation.FORGET_MEMORY
            else -> null
        }
        val type = when (entry.destination) {
            "Timers" -> "Timer"; "Lembretes" -> "Lembrete"; "Tarefas" -> "Tarefa"; "Memórias" -> "Memória"; else -> "Conversa"
        }
        suspend fun candidates(operation: ArchiveOperation): List<ArchiveRequest> = when (operation) {
            ArchiveOperation.CANCEL_TIMER -> timers.pending().filter { it.targetId == id && it.operation == TimerOperation.CANCEL }
                .map { ArchiveRequest(it.actionId, it.version, operation, it.title) }
            ArchiveOperation.CANCEL_REMINDER -> reminders.pending().filter { it.targetId == id && it.operation == ReminderOperation.CANCEL }
                .map { ArchiveRequest(it.actionId, it.version, operation, it.title) }
            ArchiveOperation.FORGET_MEMORY -> memories.pending().filter { it.targetId == id && it.operation == MemoryOperation.DELETE }
                .map { ArchiveRequest(it.actionId, it.version, operation, it.content) }
            ArchiveOperation.COMPLETE, ArchiveOperation.CANCEL_TASK -> {
                val verb = if (operation == ArchiveOperation.COMPLETE) TaskOperation.COMPLETE else TaskOperation.CANCEL
                tasks.pending().filter { it.targetId == id && it.operation == verb }
                    .map { ArchiveRequest(it.actionId, it.version, operation, it.title) }
            }
        }
        suspend fun submit(operation: ArchiveOperation, identity: UUID, trace: UUID): Boolean = when (operation) {
            ArchiveOperation.COMPLETE -> tasks.change(CompleteTask(id, checkNotNull(record.taskVersion), identity, trace)) == TaskStatusResult.QUEUED
            ArchiveOperation.CANCEL_TASK -> tasks.change(CancelTask(id, checkNotNull(record.taskVersion), identity, trace)) == TaskStatusResult.QUEUED
            ArchiveOperation.CANCEL_TIMER -> timers.change(CancelTimer(id, checkNotNull(record.timerVersion), identity, trace)) == TimerStatusResult.QUEUED
            ArchiveOperation.CANCEL_REMINDER -> reminders.change(CancelReminder(id, checkNotNull(record.reminderVersion), identity, trace)) == ReminderStatusResult.QUEUED
            ArchiveOperation.FORGET_MEMORY -> memories.change(ForgetMemory(id, checkNotNull(record.memoryVersion), identity, trace)) == MemoryStatusResult.QUEUED
        }
        fun run(action: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try { action() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (interrupted: InterruptedException) { Thread.currentThread().interrupt(); throw interrupted }
                catch (_: Exception) { message = "Não foi possível consultar o pedido. Confira o registro antes de tentar novamente." }
                finally { busy = false }
            }
        }
        fun bind(pending: List<ArchiveRequest>) {
            bound = pending.singleOrNull()?.takeIf {
                it.preview != null && (it.operation != ArchiveOperation.COMPLETE || it.preview == entry.title)
            }
            if (bound == null) message = if (pending.isEmpty()) "O pedido ainda não está disponível para confirmação."
                else "Há um pedido que requer revisão em ${entry.destination}."
        }
        fun prepare(operation: ArchiveOperation) = run {
            if (bound != null) return@run
            message = null
            val pending = candidates(operation)
            if (pending.isNotEmpty() || awaiting != null) { bind(pending); return@run }
            awaiting = operation
            if (submit(operation, UUID.randomUUID(), UUID.randomUUID())) bind(candidates(operation))
            else {
                awaiting = null
                message = "O pedido não foi recebido. Confira o estado atual do registro."
                refresh()
            }
        }
        fun decide(request: ArchiveRequest, yes: Boolean) = run {
            val action = request.actionId
            val version = request.version
            val outcome = when (request.operation) {
                ArchiveOperation.CANCEL_TIMER -> (if (yes) timers.confirm(action, version) else timers.dismiss(action, version)).archiveOutcome()
                ArchiveOperation.CANCEL_REMINDER -> (if (yes) reminders.confirm(action, version) else reminders.dismiss(action, version)).archiveOutcome()
                ArchiveOperation.FORGET_MEMORY -> (if (yes) memories.confirm(action, version) else memories.dismiss(action, version)).archiveOutcome()
                ArchiveOperation.COMPLETE, ArchiveOperation.CANCEL_TASK ->
                    (if (yes) tasks.confirm(action, version) else tasks.dismiss(action, version)).archiveOutcome()
            }
            if (outcome != ArchiveOutcome.UNAVAILABLE) bound = null
            decisionQueued = outcome == ArchiveOutcome.QUEUED
            awaiting = if (decisionQueued) request.operation else null
            message = when (outcome) {
                ArchiveOutcome.APPLIED -> if (yes) request.operation.success else "Pedido descartado."
                ArchiveOutcome.QUEUED -> "Pedido recebido. Aguardando o resultado."
                ArchiveOutcome.REJECTED -> "O pedido mudou. Confira o estado atual."
                ArchiveOutcome.UNAVAILABLE -> "O pedido está indisponível agora."
                ArchiveOutcome.FORGOTTEN -> "A memória já foi esquecida."
            }
            if (outcome == ArchiveOutcome.REJECTED || outcome == ArchiveOutcome.UNAVAILABLE) refresh()
            if (request.operation == ArchiveOperation.FORGET_MEMORY &&
                ((yes && outcome == ArchiveOutcome.APPLIED) || outcome == ArchiveOutcome.FORGOTTEN)) open("Arquivo")
        }
        LaunchedEffect(id) {
            // The Arquivo checkbox can arrive here with an already prepared completion request.
            if (record.taskVersion != null) run {
                val pending = candidates(ArchiveOperation.COMPLETE)
                if (pending.isNotEmpty()) bind(pending)
            }
        }
        val canBegin = !busy && bound == null && !decisionQueued
        val selection = bound
        val timerSeconds = if (entry.destination == "Timers") archiveTimerSeconds(record) else null
        val status = entry.label.substringAfter(" · ", "")
        LazyColumn(Modifier.fillMaxSize().testTag("orion_archive_detail"), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                if (receipt != null) {
                    Spacer(Modifier.height(18.dp))
                    Text("✓  $receipt", color = colors.secondary, fontSize = 14.sp)
                    if (record.reminderVersion != null && entry.destination == "Lembretes") {
                        Spacer(Modifier.height(8.dp))
                        FileAction("Configurar aviso falado", sectionIcon(entry.destination),
                            { open("ferramentas/Lembretes/$id") }, primary = true)
                    }
                }
                Spacer(Modifier.height(29.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(sectionIcon(entry.destination)), null, Modifier.size(17.dp), tint = colors.secondary)
                    Text(type, color = colors.secondary, fontSize = 13.sp)
                }
                Spacer(Modifier.height(12.dp))
                OrionPageHeading(entry.title)
                Spacer(Modifier.height(7.dp))
                val feminine = entry.destination == "Memórias" || entry.destination == "Tarefas"
                Text(stamp(entry)?.let { (if (feminine) "Criada em " else "Criado em ") + it } ?: "Data de criação não registrada",
                    fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(23.dp))
            }
            if (record.checked != null) item {
                val enabled = canBegin && record.taskVersion != null && (awaiting == null || awaiting == ArchiveOperation.COMPLETE)
                val label = if (record.checked) "Concluída" else if (record.taskVersion != null) "Marcar como concluída" else status
                val shape = RoundedCornerShape(9.dp)
                Row(Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outline, shape)
                    .toggleable(record.checked, enabled = enabled, role = Role.Checkbox) { prepare(ArchiveOperation.COMPLETE) }
                    .heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(record.checked, onCheckedChange = null, enabled = record.taskVersion != null || record.checked,
                        modifier = Modifier.size(20.dp).testTag("orion_archive_task_mark"))
                    Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                if (selection?.operation == ArchiveOperation.COMPLETE) OrionConfirmationBranch(
                    { decide(selection, false) }, { decide(selection, true) }, !busy, confirmDescription = "Confirmar conclusão")
            }
            if (entry.destination == "Timers" || record.reminderTime != null) item {
                val clock = record.reminderTime
                val reading = if (clock != null) clock.format(DateTimeFormatter.ofPattern("HH:mm"))
                    else timerSeconds?.let(::archiveCountdown) ?: "––:––"
                val secondary = if (clock == null) {
                    if (timerSeconds == 0L && status == "Em andamento") "Encerrado" else status
                } else when (clock.toLocalDate()) {
                    today -> "Hoje"; today?.plusDays(1L) -> "Amanhã"
                    else -> clock.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("pt-BR"))).replace(".", "")
                }
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(vertical = 17.dp), verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(reading, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                        fontSize = 29.sp, lineHeight = 33.sp, fontWeight = FontWeight(450), letterSpacing = (-1.8).sp)
                    Text(secondary, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurfaceVariant)
                }
                HorizontalDivider(color = colors.outlineVariant)
                if (entry.destination == "Timers") {
                    record.info?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant) }
                    val clockNote = when (record.clockBasis) {
                        TimerClockBasis.WALL_FALLBACK -> "Estimativa após reinício baseada no relógio civil."
                        TimerClockBasis.UNAVAILABLE -> "Relógio indisponível"
                        else -> null
                    }
                    if (clockNote != null) Text(clockNote, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (clock != null && status == "Cancelado") {
                    Spacer(Modifier.height(8.dp))
                    Text(status, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
            if (!sourcePhrase.isNullOrBlank()) item {
                Spacer(Modifier.height(20.dp))
                Text("Pedido original", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(sourcePhrase, style = MaterialTheme.typography.bodyMedium, fontSize = 14.sp)
            }
            item {
                Spacer(Modifier.height(24.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (entry.destination == "Lembretes" || entry.destination == "Memórias") {
                        val label = if (entry.destination == "Lembretes") "Alertas e adiamento" else "Conteúdo e afirmações"
                        FileAction(label, sectionIcon(entry.destination), { open("ferramentas/${entry.destination}/$id") }, primary = true)
                    }
                    FileAction("Ver arquivo", network.orion.feature.home.R.drawable.orion_archive, { open("Arquivo") },
                        primary = entry.destination == "Timers" || entry.destination == "Tarefas")
                }
                Spacer(Modifier.height(22.dp))
                HorizontalDivider(color = colors.outlineVariant)
                Spacer(Modifier.height(16.dp))
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FileAction("Voltar ao início", R.drawable.orion_home, home)
                    if (destructive != null) Column {
                        val label = when (destructive) {
                            ArchiveOperation.CANCEL_TIMER -> "Cancelar timer"; ArchiveOperation.CANCEL_REMINDER -> "Cancelar lembrete"
                            ArchiveOperation.CANCEL_TASK -> "Cancelar tarefa"; ArchiveOperation.FORGET_MEMORY -> "Esquecer memória"
                            ArchiveOperation.COMPLETE -> error("Unexpected destructive operation.")
                        }
                        FileAction(label, R.drawable.orion_trash, { prepare(destructive) },
                            enabled = canBegin && (awaiting == null || awaiting == destructive), danger = true)
                        if (selection?.operation == destructive) {
                            if (selection.preview != entry.title) Text(selection.preview.orEmpty(), fontSize = 13.sp,
                                modifier = Modifier.padding(top = 8.dp), color = colors.onSurfaceVariant)
                            OrionConfirmationBranch({ decide(selection, false) }, { decide(selection, true) }, !busy,
                                confirmDescription = if (destructive == ArchiveOperation.FORGET_MEMORY) "Confirmar esquecimento" else "Confirmar cancelamento")
                        }
                    }
                }
            }
            if (message != null) item {
                Spacer(Modifier.height(14.dp))
                Text(message.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (decisionQueued) TextButton(enabled = !busy, onClick = { run { refresh() } }) { Text("Atualizar estado") }
            }
        }
    }
}

@Composable
private fun archiveTimerSeconds(record: OrionArchiveRecord): Long? {
    val initial = record.remainingMillis ?: return null
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val seconds by produceState(((initial - record.observed.elapsedNow().inWholeMilliseconds).coerceAtLeast(0) + 999) / 1000, record, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                val remaining = (initial - record.observed.elapsedNow().inWholeMilliseconds).coerceAtLeast(0)
                value = (remaining + 999) / 1000
                if (remaining == 0L) break
                kotlinx.coroutines.delay((remaining - 1) % 1000 + 1)
            }
        }
    }
    return seconds
}

private fun archiveCountdown(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return (if (hours > 0) "$hours:" else "") + "%02d:%02d".format(Locale.ROOT, minutes, seconds % 60)
}

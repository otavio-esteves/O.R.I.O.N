package network.orion.feature.reminders

import network.orion.feature.home.*
import java.util.UUID
import android.app.DatePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt
import android.app.TimePickerDialog
import androidx.compose.ui.platform.LocalContext
import java.time.ZonedDateTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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
import network.orion.core.commands.reminders.*
import network.orion.core.orchestrator.reminders.*
import network.orion.core.queries.OrionRecordCursor
import network.orion.core.queries.reminders.*

/** Sensitive drafts stay in transient memory; only submitted requests enter encrypted Core storage. */
@Composable
fun RemindersScreen(gateway: ReminderGateway, recoveryVersion: Instant? = null,
    deliveryGateway: ReminderDeliveryGateway? = null, onRequestNotificationPermission: (() -> Unit)? = null,
    onRequestExactAccess: (() -> Unit)? = null,
    ambientReminder: CreateReminder? = null,
    onPrepareAmbientReminder: (suspend (CreateReminder) -> CreateReminderResult)? = null,
    onDismissAmbientReminder: ((CreateReminder) -> Unit)? = null,
    initialTitle: String = "", initialAfterMinutes: Long = 10L, initialCivilTime: ZonedDateTime? = null,
    nowForCivilReview: (() -> Instant)? = null,
    editor: Boolean = false, sourcePhrase: String? = null,
    onCloseEditor: () -> Unit = {}, onCreated: (UUID) -> Unit = {}, pendingTargetId: UUID? = null,
    archiveTools: Boolean = false, recordId: UUID? = null,
) {
    if (editor) {
        ReminderEditor(gateway, initialTitle, initialAfterMinutes, initialCivilTime, nowForCivilReview, sourcePhrase, onCloseEditor, onCreated, pendingTargetId)
        return
    }
    val scope = rememberCoroutineScope()
    var deliveryPreview by remember { mutableStateOf<ReminderDeliveryPreview?>(null) }
    var deliveryReminder by remember { mutableStateOf<ReminderSummary?>(null) }
    var seriesPreview by remember { mutableStateOf<ReminderSeriesPreview?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var minutes by remember(initialAfterMinutes) { mutableStateOf(initialAfterMinutes.toString()) }
    var civil by remember(initialCivilTime) { mutableStateOf(initialCivilTime?.toLocalDateTime()) }
    val offset = civil?.let { initialCivilTime?.zone?.rules?.getValidOffsets(it)?.singleOrNull() }
    val context = LocalContext.current
    var submission by remember { mutableStateOf<CreateReminder?>(null) }
    var rows by remember { mutableStateOf<List<ReminderSummary>?>(null) }
    var next by remember { mutableStateOf<OrionRecordCursor?>(null) }
    var pending by remember { mutableStateOf<List<ReminderConfirmation>>(emptyList()) }
    var activeWork by remember { mutableIntStateOf(0) }
    val busy = activeWork > 0
    val validInterval = (minutes.toLongOrNull() ?: 0) in 1L..525_600L
    var message by remember { mutableStateOf<String?>(null) }
    suspend fun reload() {
        if (archiveTools) {
            rows = if (recordId == null) emptyList() else listOfNotNull(gateway.find(recordId))
            next = null
        } else {
            val page = gateway.list(GetReminders())
            rows = page?.items
            next = page?.next
        }
        pending = gateway.pending().filter { !archiveTools || if (recordId == null) it.operation == ReminderOperation.CREATE else it.targetId == recordId }
        if (rows == null) message = "Lembretes indisponíveis. Consulte o diagnóstico."
        else if (message == "Lembretes indisponíveis. Consulte o diagnóstico.") message = null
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
    LaunchedEffect(gateway, recoveryVersion, recordId) {
        activeWork++
        try { gateway.processPending(); reload() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "Lembretes indisponíveis. Consulte o diagnóstico." }
        finally { activeWork-- }
    }
    LazyColumn(contentPadding = PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize().testTag("orion_reminders").semantics {
        stateDescription = if (busy) "Carregando lembretes" else "Lembretes atualizados"
    }) {
        item {
            OrionPageHeading(
                title = if (!archiveTools) "Lembretes" else if (recordId == null) "Alertas e sugestões" else "Alertas e adiamento",
                description = when {
                    deliveryGateway == null -> "Lembretes ficam salvos. Alertas automáticos ainda não estão disponíveis."
                    archiveTools && recordId == null -> "Abra um lembrete no Arquivo para escolher como receber o aviso."
                    else -> "Escolha um aviso falado ou uma notificação e confirme a entrega."
                },
            )
        }
        if (recordId == null && ambientReminder != null && onPrepareAmbientReminder != null) item {
            val scheduledAt = remember(ambientReminder.scheduledAt, ambientReminder.zoneId) {
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.forLanguageTag("pt-BR"))
                    .withZone(ambientReminder.zoneId).format(ambientReminder.scheduledAt)
            }
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_ambient_reminder_review")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Sugestão da escuta ambiental", style = MaterialTheme.typography.labelLarge)
                    Text("${ambientReminder.title} · $scheduledAt")
                    Button(shape = MaterialTheme.shapes.small, enabled = !busy, onClick = { run {
                        message = when (onPrepareAmbientReminder(ambientReminder)) {
                            CreateReminderResult.QUEUED -> "Falta confirmar para salvar o lembrete."
                            CreateReminderResult.REJECTED -> "A sugestão ficou indisponível. Revise o horário."
                            CreateReminderResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente quando o app estiver pronto."
                        }
                        reload()
                    } }) { Text("Preparar lembrete") }
                    onDismissAmbientReminder?.let { dismiss ->
                        TextButton(enabled = !busy, onClick = { dismiss(ambientReminder) }) { Text("Dispensar sugestão") }
                    }
                }
            }
        }
        if (!archiveTools) item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { if (activeWork == 0) { title = it; submission = null } },
                        label = { Text("Do que você quer se lembrar?") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val local = civil
                    if (local != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                DatePickerDialog(context, { _, year, month, day ->
                                    civil = java.time.LocalDate.of(year, month + 1, day).atTime(local.toLocalTime())
                                    submission = null
                                }, local.year, local.monthValue - 1, local.dayOfMonth).show()
                            }, enabled = !busy) { Text(local.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))) }
                            OutlinedButton(onClick = {
                                TimePickerDialog(context, { _, hour, minute ->
                                    civil = local.toLocalDate().atTime(hour, minute)
                                    submission = null
                                }, local.hour, local.minute, true).show()
                            }, enabled = !busy) { Text(local.format(DateTimeFormatter.ofPattern("HH:mm"))) }
                        }
                        if (offset == null) Text("Escolha um horário com uma única correspondência neste fuso.")
                    } else OutlinedTextField(value = minutes, onValueChange = { if (!busy) { minutes = it; submission = null } },
                        label = { Text("Daqui a quantos minutos?") }, singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = minutes.isNotEmpty() && !validInterval,
                        supportingText = if (minutes.isNotEmpty() && !validInterval) {
                            { Text("Use um intervalo de 1 a 525.600 minutos.") }
                        } else null,
                        modifier = Modifier.fillMaxWidth())
                    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
                        enabled = !busy && title.isNotBlank() && (if (local != null) offset != null else validInterval), onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        if (local != null && offset != null && (nowForCivilReview?.invoke()?.let { local.toInstant(offset) <= it } == true)) {
                            message = "Escolha um dia e horário no futuro."
                            return@Button
                        }
                        val command = submission ?: (if (local != null && offset != null && initialCivilTime != null) {
                            CreateReminder(UUID.randomUUID(), title, local.toInstant(offset), initialCivilTime.zone,
                                UUID.randomUUID(), UUID.randomUUID())
                        } else gateway.prepareCreate(UUID.randomUUID(), title, minutes.toLongOrNull() ?: 0,
                            UUID.randomUUID(), UUID.randomUUID()))?.also { submission = it }
                        if (command == null) { message = "Revise o intervalo informado."; return@Button }
                        run {
                            when (gateway.create(command)) {
                                CreateReminderResult.QUEUED -> { title = ""; civil = null; submission = null; message = "Falta confirmar para salvar o lembrete." }
                                CreateReminderResult.REJECTED -> message = "Revise o título ou atualize o estado do pedido."
                                CreateReminderResult.UNAVAILABLE -> message = "Pedido não recebido. Tente novamente quando o app estiver pronto."
                            }
                            reload()
                        }
                    }) { Text("Revisar lembrete") }
                }
            }
        }
        message?.let { feedback -> item { Text(feedback, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (deliveryGateway != null) item {
            Column {
                onRequestNotificationPermission?.let { TextButton(onClick = it) { Text("Permitir notificações") } }
                onRequestExactAccess?.let { TextButton(onClick = it) { Text("Permitir alertas exatos") } }
            }
        }
        seriesPreview?.let { preview -> item {
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_reminder_series_confirmation")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Confirmar estes ${preview.occurrences.size} alertas?")
                    Text(deliveryReminder?.title ?: "Lembrete selecionado")
                    Text("Cada notificação mostrará: Você tem um lembrete.")
                    Text("Solicitar horário exato quando permitido; caso contrário, usar entrega aproximada. " +
                        "Cada alerta pode chegar até 24 horas depois após uma interrupção. " +
                        "Cancelar ou adiar interrompe os próximos alertas desta série.")
                    for (occurrence in preview.occurrences) {
                        Text(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX '['VV']'")
                            .withZone(preview.rule.zoneId).format(occurrence.delivery.scheduledAt))
                    }
                    Button(shape = MaterialTheme.shapes.small, enabled = !busy, onClick = { run {
                        message = when (deliveryGateway?.confirmSeries(preview)) {
                            ReminderDeliveryOutcome.ENABLED -> { seriesPreview = null; "Série de alertas autorizada." }
                            ReminderDeliveryOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
                            else -> "A série mudou ou não pôde ser ativada. Atualize e revise os horários."
                        }
                        reload()
                    } }) { Text("Confirmar todos os horários") }
                    TextButton(onClick = { seriesPreview = null }) { Text("Fechar prévia") }
                }
            }
        } }
        deliveryPreview?.let { preview -> item {
            OrionPanel(Modifier.testTag("orion_reminder_delivery_confirmation")) {
                val spokenText = preview.spokenText
                Text(if (spokenText == null) "Ativar um alerta para este lembrete?" else "Autorizar o aviso em voz alta?",
                    Modifier.semantics { heading() }, style = OrionTextStyle(19f, 620, 24f, -.35f))
                Text(deliveryReminder?.title ?: "Lembrete selecionado", style = MaterialTheme.typography.titleMedium)
                val zone = try { java.time.ZoneId.of(deliveryReminder?.zoneId.orEmpty()) }
                    catch (_: java.time.DateTimeException) { java.time.ZoneId.of("UTC") }
                Text(DateTimeFormatter.ofPattern("dd/MM/uuuu 'às' HH:mm '('VV')'",
                    Locale.forLanguageTag("pt-BR")).withZone(zone).format(preview.scheduledAt),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (spokenText != null) {
                    Text("“$spokenText”", style = OrionTextStyle(20f, 550, 27f, -.35f))
                    Text("O Orion poderá falar mesmo com a tela bloqueada.", style = MaterialTheme.typography.bodyMedium)
                    Text("Das 22h às 8h, com atraso de 15 minutos ou mais, ou se o áudio estiver indisponível, " +
                        "você receberá a notificação “Você tem um lembrete.”", style = MaterialTheme.typography.bodyMedium)
                } else Text("A notificação mostrará: Você tem um lembrete.")
                Text("Solicitar horário exato quando permitido; caso contrário, usar entrega aproximada. " +
                    "Após interrupção, este único alerta pode chegar até 24 horas depois. Adiar exige nova ativação.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small, enabled = !busy, onClick = { run {
                    message = when (deliveryGateway?.confirm(preview)) {
                        ReminderDeliveryOutcome.ENABLED -> { deliveryPreview = null; "Alerta autorizado. Consulte a precisão após atualizar." }
                        ReminderDeliveryOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
                        else -> "Não foi possível ativar o alerta. Atualize e confirme novamente."
                    }
                    reload()
                } }) { Text(if (spokenText == null) "Confirmar alerta único" else "Autorizar aviso falado") }
                TextButton(onClick = { deliveryPreview = null; deliveryReminder = null }) { Text("Fechar prévia") }
            }
        } }

        if (pending.isNotEmpty()) item {
            Text("Aguardando sua confirmação", modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
        }
        items(pending, key = { "pending/${it.actionId}" }) { action ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_reminder_confirmation")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val verb = when (action.operation) { ReminderOperation.CREATE -> "Criar"; ReminderOperation.SNOOZE -> "Adiar"; ReminderOperation.CANCEL -> "Cancelar" }
                    Text("$verb este lembrete?", style = MaterialTheme.typography.titleMedium)
                    Text(action.title ?: "Conteúdo indisponível ou pedido desatualizado. Descarte este pedido e tente novamente.")
                    Column {
                        Button(shape = MaterialTheme.shapes.small, enabled = !busy && action.title != null, onClick = { run {
                            message = when (gateway.confirm(action.actionId, action.version)) {
                                ReminderOperationOutcome.APPLIED -> "Alteração concluída."
                                ReminderOperationOutcome.QUEUED -> "Confirmação recebida. Atualize para consultar o resultado."
                                ReminderOperationOutcome.REJECTED -> "Pedido desatualizado ou confirmação expirada. Atualize e confirme novamente."
                                ReminderOperationOutcome.UNAVAILABLE -> "Confirmação não recebida. Tente novamente."
                            }
                            reload()
                        } }) { Text(when (action.operation) { ReminderOperation.CREATE -> "Confirmar criação"; ReminderOperation.SNOOZE -> "Confirmar adiamento"; ReminderOperation.CANCEL -> "Confirmar cancelamento" }) }
                        TextButton(enabled = !busy, onClick = { run {
                            message = when (gateway.dismiss(action.actionId, action.version)) {
                                ReminderOperationOutcome.APPLIED -> "Pedido descartado."
                                ReminderOperationOutcome.QUEUED -> "Descarte recebido. Atualize para consultar o resultado."
                                else -> "Não foi possível descartar. Atualize o pedido."
                            }; reload()
                        } }) { Text("Descartar pedido") }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (archiveTools && recordId != null) "Lembrete selecionado" else if (archiveTools) "Sugestões" else "Lembretes salvos", modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = !busy, onClick = { run { deliveryGateway?.processPending(); gateway.processPending(); reload() } }) { Text("Atualizar") }
            }
        }
        if (rows?.isEmpty() == true && !busy && (!archiveTools || recordId != null || ambientReminder == null)) item {
            Text(if (archiveTools && recordId != null) "Este lembrete já não está disponível." else if (archiveTools) "Nenhuma sugestão pendente." else "Você ainda não tem lembretes salvos.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows.orEmpty(), key = { "reminder/${it.reminderId}" }) { reminder ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("orion_reminder_row")) {
                Column(Modifier.padding(16.dp)) {
                    Text(reminder.title ?: "Conteúdo do lembrete indisponível", style = MaterialTheme.typography.titleMedium)
                    network.orion.feature.home.OrionCreatedAt(reminder.createdAt, "Criado em")
                    Text(try {
                        java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
                            .withZone(java.time.ZoneId.of(reminder.zoneId)).format(reminder.scheduledAt) + " (${reminder.zoneId})"
                    } catch (_: java.time.DateTimeException) { "Horário indisponível" })
                    Spacer(Modifier.height(6.dp))
                    Text(if (deliveryGateway == null) "Alertas: indisponíveis nesta versão" else when (reminder.alertState) {
                        ReminderAlertState.DISABLED -> "Alerta: não ativado"
                        ReminderAlertState.AWAITING_SCHEDULE -> "Alerta autorizado: aguardando agendamento"
                        ReminderAlertState.SCHEDULED -> if (reminder.precision == "EXACT") "Alerta: exato" else "Alerta: aproximado"
                        ReminderAlertState.DELIVERED -> "Alerta entregue"
                        ReminderAlertState.UNCERTAIN -> "Entrega incerta: revisão necessária, sem repetição automática"
                        ReminderAlertState.EXPIRED -> "Alerta indisponível ou expirado"
                    })
                    if (deliveryGateway != null && reminder.state == ReminderState.PENDING &&
                        reminder.contentState == ReminderContentState.READABLE && reminder.alertState == ReminderAlertState.DISABLED) {
                        TextButton(enabled = !busy, onClick = { run {
                            when (val prepared = deliveryGateway.prepare(reminder.reminderId, reminder.version)) {
                                is ReminderDeliveryPreparation.Ready -> { deliveryPreview = prepared.preview; deliveryReminder = reminder; seriesPreview = null }
                                else -> message = "Não foi possível preparar o alerta. Verifique as notificações e atualize o lembrete."
                            }
                        } }) { Text("Ativar alerta único") }
                        TextButton(enabled = !busy, onClick = { run {
                            when (val prepared = deliveryGateway.prepareSpoken(reminder.reminderId, reminder.version)) {
                                is ReminderDeliveryPreparation.Ready -> { deliveryPreview = prepared.preview; deliveryReminder = reminder; seriesPreview = null }
                                else -> message = "Não foi possível preparar o aviso falado. Verifique as notificações e atualize o lembrete."
                            }
                        } }) { Text("Ativar aviso falado") }
                        for ((frequency, count, label) in listOf(
                            Triple(network.orion.core.model.OrionReminderRecurrenceFrequency.DAILY, 7, "Repetir diariamente: 7 alertas"),
                            Triple(network.orion.core.model.OrionReminderRecurrenceFrequency.WEEKLY, 4, "Repetir semanalmente: 4 alertas"))) {
                            TextButton(enabled = !busy, onClick = { run {
                                val rule = network.orion.core.model.OrionReminderRecurrenceRule(frequency, 1, count,
                                    reminder.scheduledAt.atZone(java.time.ZoneId.of(reminder.zoneId)).toLocalDateTime(),
                                    java.time.ZoneId.of(reminder.zoneId))
                                when (val prepared = deliveryGateway.prepareSeries(reminder.reminderId, reminder.version, rule)) {
                                    is ReminderSeriesPreparation.Ready -> {
                                        seriesPreview = prepared.preview; deliveryReminder = reminder; deliveryPreview = null
                                    }
                                    else -> message = "Não foi possível preparar a série. Verifique notificações e horários."
                                }
                            } }) { Text(label) }
                        }
                    }
                    Text(when (reminder.state) { ReminderState.PENDING -> "Pendente"; ReminderState.FIRED -> "Disparado"; ReminderState.CANCELLED -> "Cancelado" })
                    if (reminder.state == ReminderState.PENDING && reminder.contentState == ReminderContentState.READABLE) {
                        Row {
                            val operations = if (archiveTools) listOf(ReminderStatusOperation.SNOOZE) else ReminderStatusOperation.entries
                            for (operation in operations) {
                                TextButton(enabled = !busy, onClick = { run {
                                    val key = UUID.randomUUID(); val trace = UUID.randomUUID()
                                    val command = if (operation == ReminderStatusOperation.SNOOZE) gateway.prepareSnooze(reminder.reminderId, reminder.version, reminder.scheduledAt, 10, key, trace)
                                        else CancelReminder(reminder.reminderId, reminder.version, key, trace)
                                    message = when (if (command == null) ReminderStatusResult.REJECTED else gateway.change(command)) {
                                        ReminderStatusResult.QUEUED -> "Pedido recebido. Confirme abaixo."
                                        ReminderStatusResult.REJECTED -> "O lembrete mudou. Atualize e tente novamente."
                                        ReminderStatusResult.UNAVAILABLE -> "Pedido não recebido. Tente novamente."
                                    }; reload()
                                } }) { Text(if (operation == ReminderStatusOperation.SNOOZE) "Adiar 10 min" else "Cancelar lembrete") }
                            }
                        }
                    }
                }
            }
        }
        if (next != null) item {
            TextButton(enabled = !busy, onClick = { run {
                val page = gateway.list(GetReminders(next))
                if (page == null) message = "Não foi possível carregar mais lembretes."
                else { rows = rows.orEmpty() + page.items; next = page.next }
            } }) { Text("Carregar mais") }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ReminderEditor(gateway: ReminderGateway, initialTitle: String, initialAfterMinutes: Long,
    initialCivilTime: ZonedDateTime?, nowForCivilReview: (() -> Instant)?, sourcePhrase: String?,
    onClose: () -> Unit, onCreated: (UUID) -> Unit, pendingTargetId: UUID?) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    val initialClock = remember(initialCivilTime, initialAfterMinutes, initialTitle) {
        initialCivilTime ?: if (initialTitle.isNotBlank() && initialAfterMinutes in 1..525_600)
            nowForCivilReview?.invoke()?.plusSeconds(initialAfterMinutes * 60L)?.atZone(java.time.ZoneId.systemDefault())
        else null
    }
    var useInterval by remember { mutableStateOf(false) }
    var interval by remember { mutableStateOf(initialAfterMinutes.toString()) }
    val intervalMinutes = interval.toLongOrNull()?.takeIf { it in 1L..525_600L }
    val zone = initialClock?.zone ?: java.time.ZoneId.systemDefault()
    var day by remember(initialClock) { mutableStateOf(initialClock?.toLocalDate()) }
    var hour by remember(initialClock) { mutableStateOf(initialClock?.toLocalTime()?.withSecond(0)?.withNano(0)) }
    val local = day?.let { date -> hour?.let(date::atTime) }
    val offset = local?.let { zone.rules.getValidOffsets(it).singleOrNull() }
    OrionCommandForm("lembrete", "Confirmar lembrete", "Assunto", title, { title = it }, sourcePhrase,
        valid = title.isNotBlank() && (if (useInterval) intervalMinutes != null else offset != null),
        onClose = onClose, onCreated = onCreated, pendingTargetId = pendingTargetId,
        invalidMessage = when {
            title.isBlank() -> "Dê um nome antes de confirmar."
            useInterval -> "Use um intervalo de 1 a 525.600 minutos."
            else -> "Escolha o dia e o horário do lembrete."
        },
        beforeSubject = {
            if (useInterval) {
                OutlinedTextField(interval, { interval = it }, label = { Text("Daqui a quantos minutos?") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
            } else ReminderClock(day, hour, nowForCivilReview?.invoke()?.atZone(zone)?.toLocalDate(),
                onDay = { day = it }, onHour = { hour = it })
            TextButton(onClick = { useInterval = !useInterval }) {
                Text(if (useInterval) "Escolher dia e hora" else "Usar intervalo em minutos")
            }
            if (!useInterval && local != null && offset == null) Text("Escolha outro horário. Este horário é ambíguo ou não existe neste fuso.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        },
        create = { target, key, trace ->
            val command = if (useInterval) {
                intervalMinutes?.let { gateway.prepareCreate(target, title, it, key, trace) }
            } else {
                val moment = if (local != null && offset != null) local.toInstant(offset) else null
                if (moment == null || nowForCivilReview?.invoke()?.let { moment <= it } == true) null
                else CreateReminder(target, title, moment, zone, key, trace)
            } ?: return@OrionCommandForm OrionFormAdmission.REJECTED
            when (gateway.create(command)) {
                CreateReminderResult.QUEUED -> OrionFormAdmission.QUEUED
                CreateReminderResult.REJECTED -> OrionFormAdmission.REJECTED
                CreateReminderResult.UNAVAILABLE -> OrionFormAdmission.UNAVAILABLE
            }
        },
        findConfirmation = { target ->
            gateway.pending().singleOrNull { it.operation == ReminderOperation.CREATE && it.targetId == target }
                ?.let {
                    it.title?.let { title -> OrionFormConfirmation(it.actionId, it.version, title) }
                }
        },
        confirm = { gateway.confirm(it.id, it.version).formOutcome() },
        dismiss = { gateway.dismiss(it.id, it.version).formOutcome() },
        modifier = Modifier.testTag("orion_reminders_editor"),
    )
}

private fun ReminderOperationOutcome.formOutcome(): OrionFormOutcome = when (this) {
    ReminderOperationOutcome.APPLIED -> OrionFormOutcome.APPLIED
    ReminderOperationOutcome.QUEUED -> OrionFormOutcome.QUEUED
    ReminderOperationOutcome.REJECTED -> OrionFormOutcome.REJECTED
    ReminderOperationOutcome.UNAVAILABLE -> OrionFormOutcome.UNAVAILABLE
}

@Composable
private fun ReminderClock(day: LocalDate?, time: LocalTime?, today: LocalDate?, onDay: (LocalDate) -> Unit,
    onHour: (LocalTime) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = Color(0xFFFFFAF4)
    val locale = remember { Locale.forLanguageTag("pt-BR") }
    val dateLabel = when (day) {
        null -> "Dia a definir"
        else -> {
            val prefix = when (day) { today -> "Hoje · "; today?.plusDays(1L) -> "Amanhã · "; else -> "" }
            prefix + day.format(DateTimeFormatter.ofPattern("d MMM", locale)).replace(".", "")
        }
    }
    val asTime = time?.format(DateTimeFormatter.ofPattern("HH:mm"))
    val selectedMinute = time?.let { it.hour * 60 + it.minute }
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.inversePrimary)
        .padding(start = 18.dp, end = 18.dp, top = 17.dp, bottom = 15.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dateLabel, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ink)
            Canvas(Modifier.size(19.dp)) {
                val stroke = 1.4.dp.toPx()
                drawCircle(ink, size.minDimension * .40f, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawLine(ink, center, Offset(center.x, size.height * .25f), stroke)
                drawLine(ink, center, Offset(size.width * .67f, size.height * .59f), stroke)
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(asTime ?: "––:––", style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
            fontSize = 65.sp, lineHeight = 68.sp, letterSpacing = (-4.9).sp, fontWeight = FontWeight(520), color = ink)
        Box(Modifier.fillMaxWidth().height(44.dp)) {
            Canvas(Modifier.fillMaxWidth().height(23.dp).align(Alignment.TopCenter)) {
                val bottom = size.height - 2.dp.toPx()
                for (i in 0..48) {
                    val x = size.width * i / 48f
                    val major = i % 6 == 0
                    drawLine(ink.copy(alpha = if (major) .94f else .64f),
                        Offset(x, bottom - (if (major) 9.dp else 4.dp).toPx()), Offset(x, bottom), 1.dp.toPx())
                }
                if (selectedMinute != null) {
                    val x = size.width * selectedMinute / 1439f
                    drawLine(ink, Offset(x, bottom - 14.dp.toPx()), Offset(x, bottom + 2.dp.toPx()), 2.dp.toPx())
                    val top = bottom - 15.dp.toPx()
                    val radius = 3.dp.toPx()
                    val marker = Path().apply { moveTo(x, top - radius); lineTo(x + radius, top)
                        lineTo(x, top + radius); lineTo(x - radius, top); close() }
                    drawPath(marker, ink)
                }
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (tick in listOf("00", "06", "12", "18", "24")) Text(tick, fontSize = 9.sp,
                    lineHeight = 11.sp, fontFamily = FontFamily.Monospace, color = ink)
            }
            Slider(value = (selectedMinute ?: 720).toFloat(), valueRange = 0f..1439f, onValueChange = { value ->
                val minute = value.roundToInt().coerceIn(0, 1439)
                onHour(LocalTime.of(minute / 60, minute % 60))
            }, modifier = Modifier.fillMaxSize().alpha(0f).semantics { contentDescription = "Ajustar horário do lembrete" })
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1.4f)) {
            Text("Dia", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = {
                val dialog = DatePickerDialog(context)
                (day ?: today)?.let { dialog.updateDate(it.year, it.monthValue - 1, it.dayOfMonth) }
                dialog.setOnDateSetListener { _, y, m, d -> onDay(LocalDate.of(y, m + 1, d)) }
                dialog.show()
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 45.dp).semantics { contentDescription = "Escolher dia" },
                colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface),
                contentPadding = PaddingValues(horizontal = 11.dp)) {
                Text(day?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) ?: "dd/mm/aaaa",
                    Modifier.fillMaxWidth(), fontSize = 16.sp, fontWeight = FontWeight.Normal)
            }
        }
        Column(Modifier.weight(1f)) {
            Text("Hora", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = {
                val seed = time ?: LocalTime.NOON
                TimePickerDialog(context, { _, h, m -> onHour(LocalTime.of(h, m)) }, seed.hour, seed.minute, true).show()
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 45.dp).semantics { contentDescription = "Escolher hora" },
                colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface),
                contentPadding = PaddingValues(horizontal = 11.dp)) {
                Text(asTime ?: "--:--", Modifier.fillMaxWidth(), fontSize = 16.sp, fontWeight = FontWeight.Normal)
            }
        }
    }
}

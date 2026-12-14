package network.orion.app

import android.os.Bundle
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import java.util.UUID
import java.time.ZoneId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import network.orion.app.resources.OrionOpeningBatteryNotice
import network.orion.app.resources.OpeningBatteryNotice
import network.orion.core.health.OrionSubsystem
import network.orion.core.time.AndroidOrionClock
import network.orion.feature.home.OrionPresence
import network.orion.feature.home.OrionPresencePosture
import network.orion.feature.home.OrionHomeEntry
import network.orion.core.common.appearance.OrionAppearance
import network.orion.core.orchestrator.tasks.TaskConfirmation
import network.orion.core.orchestrator.tasks.TaskOperation
import network.orion.core.orchestrator.tasks.TaskOperationOutcome
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import network.orion.feature.diagnostics.DiagnosticsScreen
import network.orion.feature.home.HomeScreen
import network.orion.feature.tasks.TasksScreen
import network.orion.feature.settings.SettingsScreen
import network.orion.feature.device.DeviceScreen
import network.orion.feature.activity.ActivityScreen
import network.orion.app.tasks.OrionTaskAdmissionOwner
import network.orion.app.reminders.OrionReminderAdmissionOwner
import network.orion.feature.reminders.RemindersScreen
import network.orion.app.timers.OrionTimerAdmissionOwner
import network.orion.feature.timers.TimersScreen
import network.orion.app.memories.OrionMemoryAdmissionOwner
import network.orion.feature.memories.MemoriesScreen
import network.orion.app.notifications.OrionNotificationAdmissionOwner
import network.orion.app.sentinel.OrionSentinelOpenActivity
import network.orion.app.voice.OrionAmbientControls
import network.orion.app.voice.OrionTranscriptHistoryScreen
import network.orion.app.voice.historyIssueLabel
import network.orion.app.voice.label
import network.orion.app.voice.orionAmbientStatus
import network.orion.feature.notifications.NotificationsScreen
import network.orion.core.commands.reminders.CreateReminderResult
import network.orion.voice.service.OrionAmbientListening

private const val ORION_HOME = "Início"
private const val ORION_TRANSCRIPT_HISTORY = "Histórico de transcrições"
private val orionHomeShortcuts = listOf(
    "Chat", "Voz", "Tarefas", "Lembretes", "Timers", "Memórias",
    "Notificações", "Dispositivo", "Atividade", "Diagnóstico", "Ajustes",
)

@Composable
private fun pageEntrance(route: String, offsetDp: Int): Modifier {
    val progress = remember(route) { Animatable(if (offsetDp == 0) 1f else 0f) }
    LaunchedEffect(progress) {
        if (progress.value < 1f) progress.animateTo(1f, tween(190, easing = CubicBezierEasing(.2f, .7f, .25f, 1f)))
    }
    val moving by remember(progress) { derivedStateOf { progress.value < 1f } }
    return if (moving) Modifier.graphicsLayer {
        // Blend individual drawing commands without allocating a viewport-sized alpha buffer.
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        alpha = .76f + .24f * progress.value
        translationY = offsetDp.dp.toPx() * (1f - progress.value)
    } else Modifier
}

class MainActivity : ComponentActivity() {
    private lateinit var taskChannel: OrionTaskAdmissionOwner.UiChannel
    private lateinit var reminderChannel: OrionReminderAdmissionOwner.UiChannel
    private lateinit var timerChannel: OrionTimerAdmissionOwner.UiChannel
    private lateinit var memoryChannel: OrionMemoryAdmissionOwner.UiChannel
    private lateinit var notificationChannel: OrionNotificationAdmissionOwner.UiChannel
    private lateinit var deliveryAlerts: network.orion.app.scheduling.OrionReminderDeliveryUiGateway
    private var chat: network.orion.core.orchestrator.chat.OrionChatController? = null
    private var notificationRevision by mutableLongStateOf(0L)
    private var tasksNavigation by mutableLongStateOf(0L)
    private val batteryNotice by lazy { ViewModelProvider(this)[OrionOpeningBatteryNotice::class.java] }
    private val notificationPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationRevision++
        (application as OrionApplication).mainRuntime?.refreshNotificationHealth()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val runtime = checkNotNull((application as OrionApplication).mainRuntime)
        if (intent.getBooleanExtra(OrionSentinelOpenActivity.OPEN_TASKS, false)) {
            intent.removeExtra(OrionSentinelOpenActivity.OPEN_TASKS)
            tasksNavigation++
        }
        runtime.observeForegroundStartup()
        taskChannel = runtime.taskAdmissions.openUiChannel()
        taskChannel.onWindowFocus(hasWindowFocus())
        val tasks = runtime.taskGateway(taskChannel)
        val clock = AndroidOrionClock(contentResolver)
        val chatController = network.orion.core.orchestrator.chat.OrionChatController(
            lifecycleScope, tasks, runtime.deviceGateway,
            network.orion.app.chat.OrionChatCortexAdapter(clock) {
                runtime.cortexRuntime()?.let { network.orion.app.chat.OrionOwnedChatRuntime(it, runtime::recordPreviewInference) }
            }, network.orion.core.orchestrator.chat.OrionChatMemorySource(runtime::chatMemories), wallNow = clock::wallNow).also { chat = it }
        reminderChannel = runtime.reminderAdmissions.openUiChannel()
        reminderChannel.onWindowFocus(hasWindowFocus())
        val reminders = runtime.reminderGateway(reminderChannel)
        deliveryAlerts = runtime.deliveryGateway()
        timerChannel = runtime.timerAdmissions.openUiChannel()
        timerChannel.onWindowFocus(hasWindowFocus())
        val timers = runtime.timerGateway(timerChannel)
        memoryChannel = runtime.memoryAdmissions.openUiChannel()
        memoryChannel.onWindowFocus(hasWindowFocus())
        val memories = runtime.memoryGateway(memoryChannel)
        notificationChannel = runtime.notificationAdmissions.openUiChannel()
        notificationChannel.onWindowFocus(hasWindowFocus())
        val notifications = runtime.notificationGateway(notificationChannel)
        setContent {
            val appearance by runtime.appearance.collectAsState()
            OrionTheme(appearance ?: OrionAppearance()) {
                val report by runtime.health.collectAsState()
                val sentinelEnabled by runtime.sentinelEnabled.collectAsState()
                val personalizationEnabled by runtime.personalizationEnabled.collectAsState()
                val resourceProfile by runtime.resourceProfile.collectAsState()
                val assistantRole by runtime.assistantRoleState.collectAsState()
                val transcriptHistory by runtime.transcriptHistory.collectAsState()
                val ambientDraft by runtime.ambientReminderDraft.collectAsState()
                LaunchedEffect(ambientDraft) {
                    val draft = ambientDraft ?: return@LaunchedEffect
                    while (withContext(Dispatchers.IO) { runtime.canReviewAmbientReminder(draft) }) delay(1_000)
                    runtime.dismissAmbientReminder(draft)
                }
                var routes by rememberSaveable { mutableStateOf(arrayListOf(ORION_HOME)) }
                val route = routes.last()
                var entranceOffset by remember { mutableIntStateOf(0) }
                val entrance = pageEntrance(route, entranceOffset)
                val editor = route.startsWith("criar/")
                val routeParts = remember(route) { route.split('/') }
                val archiveTools = routeParts.first() == "ferramentas"
                val recordId = remember(route) { if (archiveTools) routeParts.getOrNull(2)?.let(UUID::fromString) else null }
                val previousCategory = route.takeIf { it in archiveSections && it != "Tudo" }
                val destination = when {
                    previousCategory != null -> "Arquivo"
                    editor || archiveTools -> routeParts[1]
                    else -> route
                }
                val ownsViewport = destination == "Chat" || destination == "Voz"
                var archiveTab by rememberSaveable { mutableStateOf("Tudo") }
                fun open(name: String) {
                    val next = if (name in archiveSections) {
                        archiveTab = name
                        "Arquivo"
                    } else name
                    if (routes.last() == next) return
                    entranceOffset = if (next == ORION_HOME) -5 else 8
                    if (next == ORION_HOME) routes = arrayListOf(ORION_HOME)
                    else routes = ArrayList(routes + next)
                }
                fun back() {
                    if (routes.size > 1) {
                        entranceOffset = -5
                        routes = ArrayList(routes.dropLast(1))
                    }
                }
                LaunchedEffect(previousCategory) {
                    if (previousCategory != null) {
                        archiveTab = previousCategory
                        routes = ArrayList(routes.dropLast(1) + "Arquivo")
                    }
                }
                LaunchedEffect(tasksNavigation) { if (tasksNavigation > 0) open("Tarefas") }
                BackHandler(enabled = destination != ORION_HOME) { back() }
                var writtenDraft by remember { mutableStateOf<network.orion.app.chat.OrionWrittenDraft?>(null) }
                var reminderDialogue by remember { mutableStateOf(network.orion.app.voice.OrionReminderDialogue()) }
                var chatDraft by remember { mutableStateOf("") }
                var sourcePhrase by remember { mutableStateOf<String?>(null) }
                var startVoice by remember { mutableStateOf(false) }
                var selectedId by rememberSaveable { mutableStateOf("") }
                var selectedSection by rememberSaveable { mutableStateOf("") }
                var receipt by remember { mutableStateOf<String?>(null) }
                var recordSource by remember { mutableStateOf<String?>(null) }
                val wantsArchive = destination == ORION_HOME || destination == "Arquivo" || destination == "Registro"
                var reviewTarget by rememberSaveable { mutableStateOf<java.util.UUID?>(null) }
                var archiveRevision by remember { mutableIntStateOf(0) }
                val observedArchive = rememberOrionArchive(runtime, report.core.readiness.isStartupBarrierOpen,
                    report.lastRecovery, wantsArchive, destination == "Arquivo", archiveRevision, tasks, timers, memories, reminders)
                val archive = observedArchive.page
                val reviews = observedArchive.reviews
                var reviewId by rememberSaveable(route) { mutableStateOf<UUID?>(null) }
                var reviewVersion by rememberSaveable(route) { mutableLongStateOf(-1L) }
                LaunchedEffect(route) {
                    if (destination != "Chat") reminderDialogue.clear()
                    if (!editor) { writtenDraft = null; sourcePhrase = null; reviewTarget = null }
                }
                val scope = rememberCoroutineScope()
                var completing by remember { mutableStateOf(false) }
                var taskChoice by remember(route) { mutableStateOf<TaskConfirmation?>(null) }
                var archiveMessage by remember { mutableStateOf<String?>(null) }
                fun select(entry: OrionHomeEntry) {
                    if (entry.destination == "Chat") {
                        val snapshot = archive?.records?.find { it.entry.destination == "Chat" && it.entry.id == entry.id } ?: return
                        val version = snapshot.conversationVersion ?: return
                        if (chatController.state.value.busy) { archiveMessage = "Aguarde a conversa em andamento."; return }
                        val origin = routes.toList()
                        scope.launch {
                            val id = java.util.UUID.fromString(entry.id)
                            val transcript = memories.archived(network.orion.core.queries.memories.GetArchivedConversation(id, version))
                            if (routes != origin) return@launch
                            if (transcript == null) archiveMessage = "A conversa mudou ou já não está disponível."
                            else { reminderDialogue.clear(); chatController.showArchive(id, transcript); open("Chat") }
                        }
                        return
                    }
                    receipt = null
                    recordSource = null
                    selectedId = entry.id
                    selectedSection = entry.destination
                    open("Registro")
                }
                fun prepareDraft(text: String): Boolean {
                    if (chatController.state.value.busy) return false
                    val now = clock.wallNow()
                    val zone = ZoneId.systemDefault()
                    val lookup = network.orion.app.chat.OrionMeetingReminderQuestion.parse(text, now, zone)
                    if (lookup != null) {
                        if (!chatController.submitLocal(text) {
                            val available = runtime.taskStartupBarrier.isOpen() && runtime.reminderKernel != null
                            lookup.answer(if (available) reminders::find else null)
                        }) return false
                        reminderDialogue.clear()
                        chatDraft = ""
                        open("Chat")
                        return true
                    }
                    val draft = network.orion.app.chat.parseWrittenDraft(text, now, zone, reminderDialogue) ?: return false
                    val section = when (draft) {
                        is network.orion.app.chat.OrionWrittenDraft.AskTime -> {
                            if (!chatController.showLocalReply(text, draft.question)) return false
                            chatDraft = ""
                            open("Chat")
                            return true
                        }
                        is network.orion.app.chat.OrionWrittenDraft.Creation -> {
                            val turnId = UUID.randomUUID()
                            if (!chatController.submitLocal(text) {
                                withContext(Dispatchers.IO) { runtime.createFromDialogue(draft, turnId) }
                            }) return false
                            chatDraft = ""
                            open("Chat")
                            return true
                        }
                        is network.orion.app.chat.OrionWrittenDraft.Reminder -> {
                            val requested = draft.requested?.requestedCommand(UUID.randomUUID(), now, zone)
                            if (draft.automaticReminder != null || requested != null) {
                                if (!chatController.submitLocal(text) {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        if (requested != null) runtime.scheduleRequestedReminder(requested)
                                        else runtime.scheduleForegroundReminder(checkNotNull(draft.automaticReminder))
                                    }
                                }) return false
                                chatDraft = ""
                                open("Chat")
                                return true
                            }
                            if (!chatController.showLocalReply(text, draft.reviewMessage)) return false
                            "Lembretes"
                        }
                        is network.orion.app.chat.OrionWrittenDraft.Memory -> "Memórias"
                    }
                    writtenDraft = draft
                    sourcePhrase = text
                    open("criar/" + section)
                    return true
                }
                fun created(id: java.util.UUID) {
                    selectedId = id.toString()
                    selectedSection = destination
                    recordSource = sourcePhrase
                    receipt = when (destination) {
                        "Tarefas" -> "Tarefa criada."
                        "Timers" -> "Timer iniciado."
                        "Lembretes" -> "Lembrete criado."
                        else -> "Memória guardada."
                    }
                    archiveTab = destination
                    entranceOffset = 8
                    routes = ArrayList(routes.dropLast(1) + "Registro")
                }
                fun complete(record: OrionArchiveRecord) {
                    val version = record.taskVersion ?: return
                    if (completing) return
                    completing = true
                    scope.launch {
                        try {
                            val id = java.util.UUID.fromString(record.entry.id)
                            suspend fun existing() = tasks.pending().filter { it.targetId == id && it.operation == TaskOperation.COMPLETE }
                            fun present(requests: List<TaskConfirmation>) {
                                taskChoice = requests.singleOrNull { it.title == record.entry.title }
                                if (taskChoice == null) archiveMessage = "Confira a seção Para revisar na aba Tarefas do Arquivo."
                            }
                            val requests = existing()
                            if (requests.isNotEmpty()) {
                                present(requests)
                                return@launch
                            }
                            val result = tasks.change(network.orion.core.commands.tasks.CompleteTask(
                                id, version, java.util.UUID.randomUUID(), java.util.UUID.randomUUID()))
                            when (result) {
                                network.orion.core.commands.tasks.TaskStatusResult.QUEUED -> present(existing())
                                network.orion.core.commands.tasks.TaskStatusResult.REJECTED -> {
                                    archiveRevision++
                                    archiveMessage = "A tarefa mudou. Confira o estado atual."
                                }
                                network.orion.core.commands.tasks.TaskStatusResult.UNAVAILABLE -> archiveMessage = "Não foi possível receber o pedido agora."
                            }
                        } finally { completing = false }
                    }
                }
                fun resolveCompletion(action: TaskConfirmation, yes: Boolean) {
                    if (completing || taskChoice !== action) return
                    completing = true
                    scope.launch {
                        try {
                            val result = if (yes) tasks.confirm(action.actionId, action.version) else tasks.dismiss(action.actionId, action.version)
                            if (result != TaskOperationOutcome.UNAVAILABLE) taskChoice = null
                            archiveMessage = when (result) {
                                TaskOperationOutcome.APPLIED -> null
                                TaskOperationOutcome.REJECTED -> "A tarefa mudou. Confira o estado atual."
                                TaskOperationOutcome.QUEUED -> "Confirmação recebida. Aguardando o resultado."
                                TaskOperationOutcome.UNAVAILABLE -> "O pedido está indisponível agora."
                            }
                            if (result == TaskOperationOutcome.REJECTED || result == TaskOperationOutcome.UNAVAILABLE) archiveRevision++
                        } finally { completing = false }
                    }
                }
                val pendingReview = reviews.firstOrNull { it.actionId == reviewId && it.version == reviewVersion }
                fun resolveReview(request: ArchiveReview, yes: Boolean) {
                    if (completing || pendingReview !== request || (yes && request.preview == null)) return
                    completing = true
                    scope.launch {
                        try {
                            archiveMessage = decideArchiveReview(request, yes, tasks, timers, memories, reminders)
                            reviewId = null
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            archiveMessage = "Confira o estado do pedido antes de tentar novamente."
                            reviewId = null
                            archiveRevision++
                        } finally { completing = false }
                    }
                }
                fun refreshArchive() {
                    if (completing) return
                    completing = true
                    scope.launch {
                        try {
                            tasks.processPending()
                            timers.processPending()
                            memories.processPending()
                            reminders.processPending()
                            deliveryAlerts.processPending()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { archiveMessage = "Não foi possível atualizar todos os pedidos." }
                        finally { completing = false; archiveRevision++ }
                    }
                }
                archiveMessage?.let { message ->
                    AlertDialog(onDismissRequest = { archiveMessage = null }, text = { Text(message) },
                        confirmButton = { TextButton(onClick = { archiveMessage = null }) { Text("Fechar") } })
                }
                var taskQueues by remember { mutableStateOf<network.orion.core.health.TaskQueueDiagnostics?>(null) }
                var schedulingDiagnostics by remember { mutableStateOf<network.orion.core.health.OrionSchedulingDiagnostics?>(null) }
                val diagnosticsReader = remember(runtime) {
                    OrionDiagnosticsReader(runtime::schedulingDiagnostics,
                        { withContext(Dispatchers.IO) { runtime.taskKernel?.diagnostics() } })
                }
                LaunchedEffect(report.lastRecovery) {
                    if (report.lastRecovery != null) {
                        deliveryAlerts.onCoreRecovered()
                        deliveryAlerts.processPending()
                    }
                }
                if (destination == "Diagnóstico") {
                    OrionDiagnosticsObservation(lifecycle, diagnosticsReader, report.lastRecovery, notificationRevision) {
                        schedulingDiagnostics = it.scheduling
                        taskQueues = it.queues
                    }
                }
                if (destination == ORION_HOME) {
                    var historyLimit by rememberSaveable { mutableIntStateOf(40) }
                    val entries = archive?.takeIf { it.records.isNotEmpty() || it.isLoaded("Tudo") && it.unavailable.isEmpty() }?.records
                    val visibleHistory = remember(entries, historyLimit) { entries?.take(historyLimit)?.map { it.entry } }
                    val ambient = if (BuildConfig.ORION_AMBIENT_QUALIFICATION) orionAmbientStatus(this@MainActivity) else null
                    HomeScreen(
                        modifier = entrance,
                        shortcuts = orionHomeShortcuts, history = visibleHistory, historyCount = entries?.size,
                        onOpen = { name -> if (name == "Voz") startVoice = true; open(name) },
                        onEntry = ::select, onLoadMore = if (entries != null && entries.size > historyLimit) ({ historyLimit += 40 }) else null,
                        microphoneStatus = when (ambient) {
                            network.orion.voice.service.OrionAmbientListeningState.CAPTURING -> "Escuta ambiental ativa"
                            network.orion.voice.service.OrionAmbientListeningState.PAUSED -> "Escuta ambiental pausada"
                            null -> "Microfone desligado"
                            else -> ambient.label()
                        },
                        onReviewAmbientReminder = ambientDraft?.let { { open("ferramentas/Lembretes") } },
                    )
                } else Scaffold(
                    modifier = entrance.fillMaxSize().then(if (ownsViewport) Modifier else Modifier.imePadding()),
                    contentWindowInsets = if (ownsViewport) WindowInsets(0,0,0,0) else WindowInsets.safeDrawing,
                    containerColor = if (destination == "Chat") MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.background,
                    topBar = {
                        if (!ownsViewport && destination != "Ajustes") BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding(),
                            contentAlignment = Alignment.TopCenter) {
                            val frame = if (editor) 530.dp else 540.dp
                            val inset = if (editor) (maxWidth * .057f).coerceIn(19.dp, 33.dp)
                                else (maxWidth * .056f).coerceIn(20.dp, 34.dp)
                            Column(Modifier.widthIn(max = frame).fillMaxWidth().padding(horizontal = inset)) {
                                Row(Modifier.fillMaxWidth().height((if (editor) 63 else 67).dp),
                                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    FileAction("Voltar", network.orion.feature.home.R.drawable.orion_back, ::back)
                                    Text("O.R.I.O.N.", fontSize = (if (editor) 12 else 13).sp,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight(if (editor) 730 else 650),
                                        letterSpacing = (if (editor) .78 else 1.95).sp)
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    },
                ) { padding ->
                    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                        contentAlignment = Alignment.TopCenter) {
                        val frame = if (editor) 530.dp else 540.dp
                        val inset = if (editor) (maxWidth * .057f).coerceIn(19.dp, 33.dp)
                            else (maxWidth * .056f).coerceIn(20.dp, 34.dp)
                        Box(if (ownsViewport) Modifier.fillMaxSize() else
                            Modifier.widthIn(max = frame).fillMaxSize().padding(horizontal = inset)) {
                            when (destination) {
                                "Arquivo" -> OrionArchiveScreen(archive, ::open, ::select, ::complete, archiveTab,
                                    { archiveTab = it }, { open("criar/" + it) }, reviews,
                                    { review ->
                                        if (review.createTarget != null && review.preview != null) {
                                            reviewTarget = review.createTarget
                                            open("criar/" + review.section)
                                        } else {
                                            reviewId = review.actionId.takeUnless { it == reviewId && reviewVersion == review.version }
                                            reviewVersion = review.version
                                        }
                                    }, taskChoice, completing, ::resolveCompletion, ::refreshArchive, pendingReview, ::resolveReview,
                                    reviewsUnavailable = observedArchive.reviewsUnavailable)
                                "Registro" -> OrionArchiveDetail(archive?.records?.find { it.entry.id == selectedId && it.entry.destination == selectedSection },
                                    archive?.isLoaded(selectedSection) != true, ::open, { open(ORION_HOME) }, tasks, timers, reminders, memories,
                                    refresh = { archiveRevision++ },
                                    receipt = receipt, sourcePhrase = recordSource,
                                    today = clock.wallNow().atZone(ZoneId.systemDefault()).toLocalDate())
                                "Lembretes" -> key(route) { RemindersScreen(reminders, report.lastRecovery, deliveryAlerts,
                                    archiveTools = archiveTools, recordId = recordId,
                                    editor = editor, sourcePhrase = sourcePhrase, pendingTargetId = reviewTarget, onCloseEditor = ::back, onCreated = ::created,
                                    initialTitle = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Reminder)?.title.orEmpty(),
                                    initialAfterMinutes = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Reminder)?.afterMinutes ?: 10L,
                                    nowForCivilReview = clock::wallNow,
                                    initialCivilTime = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Reminder)?.civilTime,
                                    ambientReminder = ambientDraft?.takeIf { it.scheduledAt > clock.wallNow() },
                                    onPrepareAmbientReminder = { draft ->
                                        if (!runtime.canReviewAmbientReminder(draft)) {
                                            runtime.dismissAmbientReminder(draft)
                                            CreateReminderResult.REJECTED
                                        } else reminders.create(draft).also {
                                            if (it == CreateReminderResult.QUEUED) runtime.dismissAmbientReminder(draft)
                                        }
                                    },
                                    onDismissAmbientReminder = runtime::dismissAmbientReminder,
                                    onRequestNotificationPermission = {
                                        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                            android.content.pm.PackageManager.PERMISSION_GRANTED)
                                            notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                                    }, onRequestExactAccess = {
                                        startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                            .setData(android.net.Uri.parse("package:$packageName")))
                                    }) }
                                "Timers" -> TimersScreen(timers, report.lastRecovery, editor = editor, sourcePhrase = sourcePhrase, pendingTargetId = reviewTarget,
                                    onCloseEditor = ::back, onCreated = ::created, initialTitle = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Timer)?.title.orEmpty(),
                                    initialSeconds = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Timer)?.seconds ?: 300L)
                                "Memórias" -> key(route) { MemoriesScreen(memories, report.lastRecovery, archiveTools = archiveTools, recordId = recordId,
                                    onOpenRecord = { open("ferramentas/Memórias/$it") }, editor = editor, sourcePhrase = sourcePhrase, pendingTargetId = reviewTarget,
                                    onCloseEditor = ::back, onCreated = ::created, initialContent = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Memory)?.content.orEmpty()) }
                                "Notificações" -> NotificationsScreen(notifications, report.lastRecovery, notificationRevision,
                                    onRequestPermission = {
                                        if (Build.VERSION.SDK_INT >= 33) notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        else { notificationRevision++; runtime.refreshNotificationHealth() }
                                    },
                                    onOpenSettings = {
                                        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                                    })
                                "Dispositivo" -> DeviceScreen(runtime.deviceGateway, report.lastRecovery)
                                "Atividade" -> ActivityScreen(runtime.activityGateway, report.lastRecovery)
                                "Voz" -> network.orion.app.voice.OrionPushToTalkScreen(
                                    lifecycle, runtime.voiceTranscriptPreview, runtime::refreshVoiceHealth, reminders,
                                    openTasks = { open("Tarefas") },
                                    openReminders = { open("Lembretes") },
                                    openMemoryDraft = { draft ->
                                        writtenDraft = draft
                                        open("criar/Memórias")
                                    },
                                    openHistory = { open(ORION_TRANSCRIPT_HISTORY) },
                                    openWriting = { transcript, dialogue ->
                                        reminderDialogue = dialogue
                                        chatDraft = transcript.orEmpty()
                                        open("Chat")
                                    },
                                    onCancel = ::back, onSubmitReview = { text, dialogue ->
                                        reminderDialogue = dialogue
                                        if (!prepareDraft(text)) {
                                            val result = chatController.send(text)
                                            chatDraft = if (result == network.orion.core.orchestrator.chat.OrionChatAdmission.Accepted) "" else text
                                            open("Chat")
                                        }
                                    }, startWithVoice = startVoice, onVoiceStartHandled = { startVoice = false },
                                )
                                ORION_TRANSCRIPT_HISTORY -> OrionTranscriptHistoryScreen(transcriptHistory, reminders) {
                                    open("Lembretes")
                                }
                                "Chat" -> {
                                    val modelSetup: (@Composable () -> Unit)? = if (network.orion.app.ai.OrionS21CortexPreview.enabled) {
                                        { network.orion.app.ai.OrionCortexModelSetup(runtime) }
                                    } else null
                                    network.orion.feature.chat.ChatScreen(chatController, report.lastRecovery, memories, modelSetup,
                                        onHome = { open(ORION_HOME) }, initialDraft = chatDraft, onDraftChanged = { chatDraft = it }, onPrepareDraft = ::prepareDraft) { reading, reviewing, working, edits ->
                                        val posture = when {
                                            working -> OrionPresencePosture.WAITING
                                            reviewing -> OrionPresencePosture.REVIEW
                                            reading -> OrionPresencePosture.READING
                                            else -> OrionPresencePosture.COMPOSING
                                        }
                                        OrionPresence(Modifier.fillMaxSize(),
                                            posture = posture, editRevision = edits)
                                    }
                                }
                                "Tarefas" -> TasksScreen(tasks, report.lastRecovery, editor = editor, sourcePhrase = sourcePhrase, pendingTargetId = reviewTarget,
                                    initialTitle = (writtenDraft as? network.orion.app.chat.OrionWrittenDraft.Task)?.title.orEmpty(),
                                    onCloseEditor = ::back, onCreated = ::created)
                                "Diagnóstico" -> DiagnosticsScreen(report, runtime.databaseSchemaVersion, taskQueues, schedulingDiagnostics,
                                    platform = runtime.platformDiagnostics(), resourceProfile = resourceProfile?.name, assistantRole = assistantRole,
                                    personalizationEnabled = personalizationEnabled,
                                    ambientStatus = if (BuildConfig.ORION_AMBIENT_QUALIFICATION) orionAmbientStatus(this@MainActivity).label() else null,
                                    transcriptHistoryIssue = transcriptHistory?.issue?.collectAsState()?.value?.historyIssueLabel(),
                                    onRetry = { runtime.start() })
                                "Ajustes" -> SettingsScreen(report, sentinelEnabled, onOpenVoice = { open("Voz") },
                                    appearance = appearance, onSetAppearance = runtime::setAppearance,
                                    presencePreview = { OrionPresence(Modifier.fillMaxSize()) }, onBack = ::back,
                                    onOpenMemories = { archiveTab = "Memórias"; open("Arquivo") },
                                    onOpenArchive = { archiveTab = "Tudo"; open("Arquivo") },
                                    assistantRole = assistantRole, onConfigureAssistant = ::openDefaultAppsSettings,
                                    personalizationEnabled = personalizationEnabled,
                                    onSetPersonalizationEnabled = runtime::setPersonalizationEnabled,
                                    onSetSentinelEnabled = { enabled ->
                                        val applied = runtime.setSentinelEnabled(enabled)
                                        if (applied && enabled && Build.VERSION.SDK_INT >= 33 &&
                                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                            android.content.pm.PackageManager.PERMISSION_GRANTED
                                        ) notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        applied
                                    }, ambientControls = {
                                        if (BuildConfig.ORION_AMBIENT_QUALIFICATION) OrionAmbientControls(this@MainActivity)
                                    })
                            }
                        }
                    }
                }
                OpeningBatteryNotice(batteryNotice)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        batteryNotice.open()
    }

    override fun onStop() {
        if (!isChangingConfigurations) batteryNotice.leave()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val runtime = (application as OrionApplication).mainRuntime
        runtime?.apply {
            noteForegroundInteraction()
            refreshVoiceHealth()
            refreshAssistantRole()
        }
        deliveryAlerts.onResumed(true)
        deliveryAlerts.onWindowFocus(hasWindowFocus())
        taskChannel.onResumed(true)
        taskChannel.onWindowFocus(hasWindowFocus())
        reminderChannel.onResumed(true)
        reminderChannel.onWindowFocus(hasWindowFocus())
        timerChannel.onResumed(true)
        timerChannel.onWindowFocus(hasWindowFocus())
        memoryChannel.onResumed(true)
        memoryChannel.onWindowFocus(hasWindowFocus())
        notificationChannel.onResumed(true)
        notificationChannel.onWindowFocus(hasWindowFocus())
        notificationRevision++
        runtime?.refreshNotificationHealth()
        if (hasWindowFocus()) runtime?.nudgeUiMaintenance()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        (application as OrionApplication).mainRuntime?.noteForegroundInteraction()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(OrionSentinelOpenActivity.OPEN_TASKS, false)) tasksNavigation++
    }

    override fun onPause() {
        deliveryAlerts.onResumed(false)
        taskChannel.onResumed(false)
        reminderChannel.onResumed(false)
        timerChannel.onResumed(false)
        memoryChannel.onResumed(false)
        notificationChannel.onResumed(false)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::deliveryAlerts.isInitialized) deliveryAlerts.onWindowFocus(hasFocus)
        if (::taskChannel.isInitialized) taskChannel.onWindowFocus(hasFocus)
        if (::reminderChannel.isInitialized) reminderChannel.onWindowFocus(hasFocus)
        if (::timerChannel.isInitialized) timerChannel.onWindowFocus(hasFocus)
        if (::memoryChannel.isInitialized) memoryChannel.onWindowFocus(hasFocus)
        if (::notificationChannel.isInitialized) notificationChannel.onWindowFocus(hasFocus)
        if (hasFocus && ::deliveryAlerts.isInitialized) {
            if (BuildConfig.ORION_AMBIENT_QUALIFICATION) OrionAmbientListening.startIfAllowed(this)
            (application as OrionApplication).mainRuntime?.apply {
                refreshAssistantRole()
                nudgeUiMaintenance()
            }
        }
    }

    private fun openDefaultAppsSettings(): Boolean = try {
        // Android's default-app settings own role consent and revocation.
        startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun onDestroy() {
        chat?.close()
        chat = null
        if (::deliveryAlerts.isInitialized) deliveryAlerts.close()
        if (::taskChannel.isInitialized) taskChannel.close()
        if (::reminderChannel.isInitialized) reminderChannel.close()
        if (::timerChannel.isInitialized) timerChannel.close()
        if (::memoryChannel.isInitialized) memoryChannel.close()
        if (::notificationChannel.isInitialized) notificationChannel.close()
        super.onDestroy()
    }
}

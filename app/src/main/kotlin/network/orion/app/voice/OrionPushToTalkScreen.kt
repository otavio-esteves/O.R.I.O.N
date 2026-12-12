package network.orion.app.voice

import network.orion.feature.home.OrionPresence
import network.orion.feature.home.OrionPresencePosture
import network.orion.feature.home.OrionGlyph
import network.orion.feature.home.OrionPageHeading
import network.orion.feature.home.OrionPanel
import network.orion.feature.home.OrionPrototypeButton
import network.orion.feature.home.OrionSectionLabel
import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.view.ViewTreeObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import network.orion.app.reminders.formatReminderTime
import network.orion.app.chat.OrionWrittenDraft
import network.orion.core.commands.reminders.CreateReminderResult
import network.orion.core.ipc.OrionIpcProtocol
import network.orion.core.orchestrator.chat.OrionChatTurn
import network.orion.core.orchestrator.reminders.ReminderGateway
import network.orion.voice.ipc.IOrionPushToTalk
import network.orion.voice.ipc.IOrionPushToTalkCallback
import network.orion.voice.service.OrionVoiceControlService
import network.orion.voice.service.OrionVoiceModel
import network.orion.voice.service.OrionVoiceSessionState

@Composable
internal fun OrionPushToTalkScreen(
    lifecycle: Lifecycle,
    transcriptPreview: OrionVoiceTranscriptPreview,
    voiceHealth: (Boolean) -> Unit,
    reminders: ReminderGateway,
    openTasks: () -> Unit,
    openReminders: () -> Unit,
    openMemoryDraft: (OrionWrittenDraft.Memory) -> Unit,
    openHistory: () -> Unit,
    openWriting: (String?, OrionReminderDialogue) -> Unit = { _, _ -> },
    startWithVoice: Boolean = false,
    onVoiceStartHandled: () -> Unit = {},
    onCancel: () -> Unit = {},
    onSubmitReview: (String, OrionReminderDialogue) -> Unit = openWriting,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val windowFocus = remember(window) { snapshotFlow { window.isWindowFocused } }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<OrionVoiceSessionState?>(null) }
    var reply by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var modelPresent by remember { mutableStateOf(OrionVoiceModel.availableForVoice(context)) }
    val modelBundled = remember(context) { OrionVoiceModel.bundled(context) }
    var importing by remember { mutableStateOf(false) }
    var reviewingReminder by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val controller = remember(context, view, lifecycle, transcriptPreview) {
        OrionPushToTalkController(context, transcriptPreview, {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && view.isShown && view.hasWindowFocus()
        }) { next, text, review ->
            state = next
            reply = text ?: reply
            confirm = review || confirm
            if (next in setOf(OrionVoiceSessionState.MODEL_UNAVAILABLE, OrionVoiceSessionState.MICROPHONE_UNAVAILABLE,
                OrionVoiceSessionState.CORE_UNAVAILABLE, OrionVoiceSessionState.FAILED)) voiceHealth(true)
            if (next == OrionVoiceSessionState.SUCCEEDED) voiceHealth(false)
        }
    }
    val transcript by controller.transcript.collectAsState()
    val conversation by controller.conversation.collectAsState()
    val spokenReminder by controller.reminder.collectAsState()
    val spokenMemory by controller.memory.collectAsState()
    val memory = spokenMemory.takeIf { state == OrionVoiceSessionState.SUCCEEDED }
    val reminder = remember(state, spokenReminder, reminders) {
        if (state != OrionVoiceSessionState.SUCCEEDED) null else spokenReminder?.let {
            it.prepare(reminders, UUID.randomUUID(), UUID.randomUUID())
        }
    }
    var awaitingPermission by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Boolean?>(null) }
    var denied by remember { mutableStateOf(false) }
    val volume by controller.volume.collectAsState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        voiceHealth(false)
        val requested = awaitingPermission
        awaitingPermission = null
        denied = !granted
        message = if (granted) null else "Autorize o microfone para usar a voz."
        if (granted && requested != null) {
            scope.launch {
                if (awaitVoiceFocus(lifecycle, windowFocus)) controller.begin(requested)
            }
        }
    }
    fun startVoice(conversing: Boolean) {
        if (awaitingPermission != null) return
        message = null
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            awaitingPermission = conversing
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        denied = false
        reply = null
        confirm = false
        controller.begin(conversing)
    }
    LaunchedEffect(startWithVoice) {
        if (!startWithVoice) return@LaunchedEffect
        val focused = awaitVoiceFocus(lifecycle, windowFocus)
        onVoiceStartHandled()
        if (focused && modelPresent) startVoice(conversing = false)
    }
    fun installModel(install: suspend () -> Boolean) {
        if (importing) return
        importing = true
        message = null
        scope.launch {
            try {
                val imported = install()
                modelPresent = OrionVoiceModel.availableForVoice(context)
                voiceHealth(false)
                message = if (imported) "Modelo de voz instalado." else "Não foi possível instalar o modelo. Verifique o arquivo e o espaço livre."
            } finally {
                importing = false
            }
        }
    }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) installModel { OrionVoiceModel.install(context.applicationContext, uri) }
    }
    DisposableEffect(lifecycle, view, controller) {
        fun leaveVoiceScreen() {
            controller.close()
            state = null
            reply = null
            confirm = false
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_PAUSE) controller.refreshForeground()
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE && controller.conversation.value)
                leaveVoiceScreen()
        }
        val windowObserver = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            controller.refreshForeground()
            if (!focused && controller.conversation.value) leaveVoiceScreen()
        }
        val tree = view.viewTreeObserver
        tree.addOnWindowFocusChangeListener(windowObserver)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(windowObserver)
            else view.viewTreeObserver.removeOnWindowFocusChangeListener(windowObserver)
            controller.close()
        }
    }
    val busy = state?.terminal == false
    if (conversation || busy) DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    val recording = state == OrionVoiceSessionState.LISTENING
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val status = message ?: state?.let(::voiceStatus)
    fun reviewReminder() {
        val request = reminder ?: return
        if (reviewingReminder) return
        reviewingReminder = true
        scope.launch {
            try {
                when (reminders.create(request)) {
                    CreateReminderResult.QUEUED -> openReminders()
                    CreateReminderResult.REJECTED -> message = "Revise o pedido e tente novamente."
                    CreateReminderResult.UNAVAILABLE -> message = "O lembrete está indisponível agora."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Abra Lembretes para verificar o estado do pedido."
            } finally {
                reviewingReminder = false
            }
        }
    }
    val fromHome = androidx.compose.runtime.saveable.rememberSaveable { startWithVoice }
    if (fromHome) {
        OrionVoicePresencePage(
            state, awaitingPermission != null, denied, modelPresent, status, transcript, reply,
            confirm || reminder != null || memory != null, volume,
            listen = { onVoiceStartHandled(); startVoice(false) },
            finish = controller::finishCapture,
            stop = {
                onVoiceStartHandled()
                awaitingPermission = null
                controller.close()
                state = OrionVoiceSessionState.CANCELLED
                confirm = false
                reply = null
            },
            cancel = { controller.close(); onCancel() },
            write = {
                val draft = transcript?.takeIf { state == OrionVoiceSessionState.CORE_UNAVAILABLE || state == OrionVoiceSessionState.FAILED }
                val dialogue = controller.writingDialogue(editingTranscript = draft != null)
                controller.close()
                openWriting(draft, dialogue)
            },
            submit = { onSubmitReview(it, controller.writingDialogue(editingTranscript = true)) },
            review = {
                when {
                    memory != null -> openMemoryDraft(memory)
                    reminder != null -> reviewReminder()
                    else -> openTasks()
                }
            },
            reviewBusy = reviewingReminder,
        )
        return
    }
    val side = (LocalConfiguration.current.screenWidthDp * .056f).coerceIn(20f, 34f).dp
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().wrapContentSize(Alignment.TopCenter)
            .widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = side, end = side, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OrionPrototypeButton("Configurações", onCancel, OrionGlyph.BACK)
        val posture = when {
            denied || !modelPresent -> OrionPresencePosture.UNAVAILABLE
            awaitingPermission != null || state == OrionVoiceSessionState.CONNECTING -> OrionPresencePosture.WAITING
            recording -> OrionPresencePosture.LISTENING
            state == OrionVoiceSessionState.TRANSCRIBING || state == OrionVoiceSessionState.WAITING_FOR_CORE -> OrionPresencePosture.WAITING
            confirm || reminder != null -> OrionPresencePosture.REVIEW
            state == OrionVoiceSessionState.SPEAKING || reply != null -> OrionPresencePosture.READING
            state?.terminal == true && state != OrionVoiceSessionState.CANCELLED && state != OrionVoiceSessionState.SUCCEEDED -> OrionPresencePosture.UNAVAILABLE
            else -> OrionPresencePosture.IDLE
        }
        OrionPresence(Modifier.fillMaxWidth().height(182.dp), posture = posture, volume = volume)
        OrionPageHeading(if (recording) "Estou ouvindo." else if (posture == OrionPresencePosture.REVIEW) "Vamos revisar?" else "Em voz alta")
        if (modelPresent) {
            if (!conversation) {
                Button(
                    onClick = { if (recording) controller.finishCapture() else startVoice(conversing = false) },
                    enabled = (!busy || recording) && !importing && !reviewingReminder,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp).testTag("orion_voice_talk"),
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    VoiceControlGlyph(recording = recording, tint = LocalContentColor.current)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(when {
                            recording -> "Concluir fala"
                            state == OrionVoiceSessionState.CONNECTING -> "Preparando"
                            busy -> "Processando"
                            else -> "Falar"
                        }, style = typography.titleMedium)
                        if (!busy) Text("Um pedido por vez", style = typography.bodyMedium)
                    }
                }
            }
            if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.onSurface, style = typography.bodyLarge)
            if (!conversation && busy) TextButton(onClick = {
                controller.close()
                state = OrionVoiceSessionState.CANCELLED
            }) { Text("Cancelar") }
            if (conversation && recording) Button(onClick = controller::finishCapture,
                shape = MaterialTheme.shapes.small) { Text("Concluir fala") }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (conversation) {
                            controller.close()
                            state = OrionVoiceSessionState.CANCELLED
                        } else startVoice(conversing = true)
                    },
                    enabled = conversation || !busy && !importing && !reviewingReminder,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("orion_voice_conversation"),
                    shape = MaterialTheme.shapes.small,
                ) { Text(if (conversation) "Encerrar conversa" else "Iniciar conversa") }
                Text("Na conversa, o microfone volta a ouvir depois de cada resposta enquanto você está nesta tela.",
                    style = typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else {
            OrionPanel {
                OrionSectionLabel("Reconhecimento de fala")
                Text(
                    if (modelBundled) "Instale o modelo que acompanha o aplicativo para transcrever no próprio aparelho."
                    else "Escolha um arquivo de modelo Whisper multilíngue para transcrever no próprio aparelho.",
                    style = typography.bodyMedium, color = colors.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        if (modelBundled) installModel { OrionVoiceModel.installBundled(context.applicationContext) }
                        else modelPicker.launch(arrayOf("*/*"))
                    },
                    enabled = !importing,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("orion_voice_install"),
                    shape = MaterialTheme.shapes.small,
                ) { Text(if (importing) "Verificando modelo" else if (modelBundled) "Instalar modelo local" else "Selecionar modelo local") }
            }
            if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.onSurface, style = typography.bodyMedium)
        }
        transcript?.let { text ->
            HorizontalDivider(color = colors.outlineVariant)
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OrionSectionLabel("Sua fala")
                Text(text, style = typography.bodyLarge)
                OutlinedButton(onClick = { openWriting(text, controller.writingDialogue(editingTranscript = true)) },
                    enabled = !busy, shape = MaterialTheme.shapes.small) { Text(if (confirm || reminder != null || memory != null) "Usar como rascunho" else "Ajustar por escrito") }
            }
        }
        if (transcript == null && !busy) {
            OutlinedButton(onClick = { openWriting(null, controller.writingDialogue(editingTranscript = false)) },
                shape = MaterialTheme.shapes.small) { Text("Escrever") }
        }
        reply?.let { text ->
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("O.R.I.O.N.", color = colors.tertiary, style = typography.labelMedium)
                Text(text, style = typography.bodyLarge)
            }
        }
        if (confirm) OutlinedButton(onClick = openTasks, shape = MaterialTheme.shapes.small) { Text("Revisar em Tarefas") }
        if (memory != null) {
            OutlinedButton(onClick = { openMemoryDraft(memory) }, shape = MaterialTheme.shapes.small) { Text("Revisar em Memórias") }
        }
        if (reminder != null) {
            OrionPanel {
                Text(reminder.title, style = typography.titleMedium)
                Text(formatReminderTime(reminder.scheduledAt, reminder.zoneId), style = typography.bodyMedium)
                TextButton(enabled = !reviewingReminder, onClick = ::reviewReminder) { Text("Revisar em Lembretes") }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        OrionPrototypeButton("Histórico de transcrições", openHistory, OrionGlyph.LIBRARY,
            modifier = Modifier.heightIn(min = 48.dp))
        if (modelPresent && !busy) {
            TextButton(onClick = { modelPicker.launch(arrayOf("*/*")) }, enabled = !importing) {
                Text("Trocar arquivo do modelo", color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun VoiceControlGlyph(recording: Boolean, tint: Color) {
    Canvas(Modifier.size(30.dp)) {
        val unit = size.minDimension / 24f
        if (recording) {
            drawRoundRect(tint, Offset(4f * unit, 4f * unit), Size(16f * unit, 16f * unit), CornerRadius(3f * unit))
        } else {
            val line = 1.6f * unit
            drawRoundRect(tint, Offset(9f * unit, 2.5f * unit), Size(6f * unit, 12f * unit),
                CornerRadius(3f * unit), style = Stroke(line))
            drawArc(tint, 0f, 180f, false, Offset(5.5f * unit, 5f * unit), Size(13f * unit, 13f * unit),
                style = Stroke(line, cap = StrokeCap.Round))
            drawLine(tint, Offset(12f * unit, 18f * unit), Offset(12f * unit, 22f * unit), line, StrokeCap.Round)
            drawLine(tint, Offset(9f * unit, 22f * unit), Offset(15f * unit, 22f * unit), line, StrokeCap.Round)
        }
    }
}

/** Consume the explicit request when Android returns the window, or abandon it if the screen stops. */
internal suspend fun awaitVoiceFocus(lifecycle: Lifecycle, windowFocus: Flow<Boolean>): Boolean {
    var started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    return lifecycle.currentStateFlow.combine(windowFocus) { state, focused ->
        if (state.isAtLeast(Lifecycle.State.STARTED)) started = true
        when {
            state == Lifecycle.State.DESTROYED || started && !state.isAtLeast(Lifecycle.State.STARTED) -> false
            state.isAtLeast(Lifecycle.State.RESUMED) && focused -> true
            else -> null
        }
    }.first { it != null } == true
}

private fun voiceStatus(state: OrionVoiceSessionState) = when (state) {
    OrionVoiceSessionState.CONNECTING -> "Abrindo o microfone…"
    OrionVoiceSessionState.LISTENING -> "Pode falar. O microfone está ouvindo."
    OrionVoiceSessionState.TRANSCRIBING -> "Transcrevendo sua fala no aparelho…"
    OrionVoiceSessionState.WAITING_FOR_CORE -> "Preparando a resposta…"
    OrionVoiceSessionState.SPEAKING -> "Lendo a resposta em voz alta."
    OrionVoiceSessionState.SUCCEEDED -> null
    OrionVoiceSessionState.CANCELLED -> "Sessão de voz encerrada."
    OrionVoiceSessionState.NO_SPEECH -> "Não consegui entender a fala. Toque em Falar para repetir."
    OrionVoiceSessionState.MODEL_UNAVAILABLE -> "Modelo de voz indisponível. Selecione um arquivo compatível."
    OrionVoiceSessionState.RESOURCE_BUSY -> "O aparelho está processando outro pedido. Tente falar de novo em instantes."
    OrionVoiceSessionState.MICROPHONE_UNAVAILABLE -> "O Android não liberou o áudio. Confira o acesso ao microfone no painel rápido, a permissão do app e se outra gravação está em andamento."
    OrionVoiceSessionState.CORE_UNAVAILABLE -> "O O.R.I.O.N. ainda não conseguiu responder. Tente de novo em instantes."
    OrionVoiceSessionState.FAILED -> "A fala foi interrompida. Toque em Falar para recomeçar."
}

/** Each interactive turn uses the existing foreground control-plane binding. */
internal class OrionPushToTalkController(
    context: Context,
    private val transcriptPreview: OrionVoiceTranscriptPreview,
    private val inForeground: () -> Boolean,
    private val microphoneStartTimeoutMs: Long = 15_000,
    private val report: (OrionVoiceSessionState, String?, Boolean) -> Unit,
) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val mutableVolume = MutableStateFlow(0f)
    val volume = mutableVolume.asStateFlow()
    private val mutableTranscript = MutableStateFlow<String?>(null)
    val transcript = mutableTranscript.asStateFlow()
    private val mutableReminder = MutableStateFlow<OrionSpokenReminder?>(null)
    val reminder = mutableReminder.asStateFlow()
    private val mutableMemory = MutableStateFlow<OrionWrittenDraft.Memory?>(null)
    val memory = mutableMemory.asStateFlow()
    private val reminderDialogue = OrionReminderDialogue()
    private var beforeTranscript = reminderDialogue.fork()
    private val mutableConversation = MutableStateFlow(false)
    val conversation = mutableConversation.asStateFlow()
    private var active: Session? = null

    fun begin(conversing: Boolean = false) {
        if (active != null || conversing && !inForeground()) return
        mutableConversation.value = conversing
        beginTurn()
    }

    private fun beginTurn(history: List<OrionChatTurn> = emptyList()) {
        val session = Session(UUID.randomUUID(), history.takeIf { mutableConversation.value })
        active = session
        beforeTranscript = reminderDialogue.fork()
        mutableVolume.value = 0f
        mutableTranscript.value = null
        mutableReminder.value = null
        mutableMemory.value = null
        report(OrionVoiceSessionState.CONNECTING, null, false)
        transcriptPreview.watch(session.sessionId, mutableTranscript, mutableReminder, reminderDialogue, session.history, mutableMemory)
        session.bound = try {
            app.bindService(Intent(app, OrionVoiceControlService::class.java), session, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) { false }
        if (!session.bound) session.fail()
        else handler.postDelayed({ if (active === session && session.remote == null) session.fail() }, 4_000)
    }

    fun refreshForeground() {
        if (!inForeground()) mutableVolume.value = 0f
        active?.refreshObserver()
    }

    fun finishCapture() {
        val session = active ?: return
        session.finish = true
        mutableVolume.value = 0f
        try { session.remote?.finishCapture(MAJOR, session.id) } catch (_: RemoteException) { session.fail() }
    }

    fun writingDialogue(editingTranscript: Boolean): OrionReminderDialogue =
        if (editingTranscript) beforeTranscript.fork() else reminderDialogue.fork()

    fun close() {
        mutableConversation.value = false
        active?.release()
        mutableTranscript.value = null
        mutableReminder.value = null
        mutableMemory.value = null
        reminderDialogue.clear()
        beforeTranscript.clear()
    }

    private inner class Session(val sessionId: UUID, val history: List<OrionChatTurn>?) : ServiceConnection {
        val id = sessionId.toString()
        var remote: IOrionPushToTalk? = null
        var bound = false
        var finish = false
        private val intensityGate = network.orion.voice.ipc.OrionVoiceIntensityGate(id)
        private var observer: network.orion.voice.ipc.IOrionVoiceIntensity? = null
        private var supported = true
        private var captureComplete = false
        private val waitingForMicrophone = Runnable { if (active === this) fail() }
        private fun newObserver() = object : network.orion.voice.ipc.IOrionVoiceIntensity.Stub() {
            override fun onIntensity(extensionVersion: Int, sessionId: String, level: Int) {
                if (android.os.Binder.getCallingUid() != android.os.Process.myUid()) return
                handler.post {
                    if (active === this@Session && observer === this && !finish && inForeground() && intensityGate.accepts(extensionVersion, sessionId, level)) {
                        mutableVolume.value = level.toFloat() / network.orion.voice.ipc.OrionVoiceIntensity.MAX_LEVEL
                    }
                }
            }
        }
        fun refreshObserver() {
            val endpoint = remote ?: return
            if (!supported || active !== this) return
            val observe = !finish && !captureComplete && inForeground()
            if (observe == (observer != null)) return
            val next = if (observe) newObserver() else null
            observer = next
            supported = network.orion.voice.ipc.OrionVoiceIntensity.setObserver(endpoint, id, callback, next)
            if (!supported) observer = null
        }

        private val callback: IOrionPushToTalkCallback = object : IOrionPushToTalkCallback.Stub() {
            override fun onState(sessionId: String, state: String, text: String?, requiresConfirmation: Boolean) {
                handler.post {
                    if (this@Session !== active || sessionId != id || (text?.length ?: 0) > 4_096) return@post
                    val value = OrionVoiceSessionState.entries.firstOrNull { it.name == state } ?: return@post
                    if (value != OrionVoiceSessionState.CONNECTING) handler.removeCallbacks(waitingForMicrophone)
                    captureComplete = value != OrionVoiceSessionState.CONNECTING && value != OrionVoiceSessionState.LISTENING
                    intensityGate.listening(value == OrionVoiceSessionState.LISTENING && !finish)
                    if (value == OrionVoiceSessionState.LISTENING) refreshObserver()
                    if (value != OrionVoiceSessionState.LISTENING) mutableVolume.value = 0f
                    if (!value.terminal) {
                        report(value, text, requiresConfirmation)
                        return@post
                    }
                    val continuous = mutableConversation.value
                    val nextTurn = (continuous || transcriptPreview.expectsTimeAnswer(this@Session.sessionId)) &&
                        value == OrionVoiceSessionState.SUCCEEDED &&
                        !requiresConfirmation && mutableReminder.value == null && mutableMemory.value == null && inForeground()
                    val history = if (nextTurn) transcriptPreview.conversationAfter(this@Session.sessionId) else emptyList()
                    release()
                    mutableConversation.value = continuous && nextTurn
                    report(value, text, requiresConfirmation)
                    if (nextTurn) beginTurn(history)
                }
            }
        }
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (active !== this) return
            val endpoint = IOrionPushToTalk.Stub.asInterface(service)
            remote = endpoint
            handler.postDelayed(waitingForMicrophone, microphoneStartTimeoutMs)
            try {
                endpoint.begin(MAJOR, id, callback)
                refreshObserver()
                if (finish) endpoint.finishCapture(MAJOR, id)
            } catch (_: RemoteException) { fail() }
        }
        override fun onServiceDisconnected(name: ComponentName) = fail()
        override fun onBindingDied(name: ComponentName) = fail()
        override fun onNullBinding(name: ComponentName) = fail()
        fun fail() {
            if (active !== this) return
            release()
            mutableConversation.value = false
            report(OrionVoiceSessionState.FAILED, null, false)
        }
        fun release() {
            if (active !== this) return
            handler.removeCallbacks(waitingForMicrophone)
            active = null
            observer = null
            intensityGate.listening(false)
            mutableVolume.value = 0f
            transcriptPreview.stop(sessionId)
            try { remote?.cancel(MAJOR, id) } catch (_: RemoteException) { }
            if (bound) app.unbindService(this)
        }
    }

    private companion object { val MAJOR = OrionIpcProtocol.CURRENT.protocolMajor }
}

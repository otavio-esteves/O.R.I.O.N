package network.orion.app.resources

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import network.orion.voice.ipc.*
import network.orion.voice.service.OrionPowerPromptService

@Composable
internal fun OrionPowerConsentHost(power: OrionForegroundPower) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = androidx.compose.ui.platform.LocalView.current
    var microphonePermissionDialog by remember(power) { mutableStateOf<java.util.UUID?>(null) }
    DisposableEffect(power, lifecycle, view) {
        fun sync() = power.visible(
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && view.hasWindowFocus(),
            microphonePermissionDialog.takeIf { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        )
        val tree = view.viewTreeObserver
        val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { sync() }
        tree.addOnWindowFocusChangeListener(focus)
        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer)
        sync()
        onDispose {
            lifecycle.removeObserver(observer)
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
            power.visible(false)
        }
    }
    val question by power.question.collectAsState()
    val active = question ?: return
    key(active.id) {
        OrionPowerDialog(active, permissionDialog = { showing -> microphonePermissionDialog = active.id.takeIf { showing } }) {
            power.decide(active.id, it)
        }
    }
}

@Composable
private fun OrionPowerDialog(prompt: OrionPowerQuestion, permissionDialog: (Boolean) -> Unit, answer: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = androidx.compose.ui.platform.LocalView.current
    val id = prompt.id.toString()
    val battery = prompt.conditions.battery ?: -1
    val heat = prompt.conditions.thermal ?: -1
    val saver = when (prompt.conditions.powerSave) { true -> 1; false -> 0; null -> -1 }
    var mic by remember { mutableStateOf(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    var permissionResult by remember { mutableStateOf<Boolean?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    var service by remember { mutableStateOf<IOrionPowerPrompt?>(null) }
    var selected by remember { mutableStateOf<Boolean?>(null) }
    var audioClosed by remember { mutableStateOf(false) }
    val onAnswer by rememberUpdatedState(answer)
    fun listen() {
        try { service?.listen(OrionPowerNotice.VERSION, id) } catch (_: RemoteException) { service = null }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionResult = it }
    LaunchedEffect(permissionResult) {
        val granted = permissionResult ?: return@LaunchedEffect
        while (!view.hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) kotlinx.coroutines.delay(32)
        permissionDialog(false)
        permissionResult = null
        mic = granted
        permissionDenied = !granted
        if (granted && selected == null) listen()
    }
    fun choose(accept: Boolean) {
        if (selected != null) return
        selected = accept
        val remote = service
        if (remote == null || audioClosed) onAnswer(accept)
        else try { remote.close(OrionPowerNotice.VERSION, id) } catch (_: RemoteException) { onAnswer(accept) }
    }
    LaunchedEffect(selected) {
        if (selected != null) {
            kotlinx.coroutines.delay(3_000)
            // A dead or unresponsive optional audio service must not swallow a button choice.
            selected?.let(onAnswer)
        }
    }
    DisposableEffect(id) {
        val handler = Handler(Looper.getMainLooper())
        var alive = true
        val callback = object : IOrionPowerAnswer.Stub() {
            override fun answer(version: Int, promptId: String, choice: Int) {
                if (Binder.getCallingUid() != Process.myUid() || version != OrionPowerNotice.VERSION || id != promptId) return
                handler.post {
                    if (!alive) return@post
                    when (choice) {
                        OrionPowerNotice.ACCEPT -> choose(true)
                        OrionPowerNotice.DECLINE -> choose(false)
                        OrionPowerNotice.CLOSED -> { audioClosed = true; selected?.let(onAnswer) }
                        OrionPowerNotice.LISTENING, OrionPowerNotice.UNRECOGNIZED, OrionPowerNotice.READY -> status = choice
                    }
                }
            }
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (!alive) return
                val remote = IOrionPowerPrompt.Stub.asInterface(binder)
                service = remote
                try { remote.present(OrionPowerNotice.VERSION, id, battery, heat, saver, prompt.fromVoice && mic, callback) }
                catch (_: RemoteException) { service = null }
            }
            override fun onServiceDisconnected(name: ComponentName) { service = null; selected?.let(onAnswer) }
        }
        val bound = try { app.bindService(Intent(app, OrionPowerPromptService::class.java), conn, Context.BIND_AUTO_CREATE) }
            catch (_: SecurityException) { false }
        onDispose {
            alive = false
            try { service?.close(OrionPowerNotice.VERSION, id) } catch (_: RemoteException) { }
            if (bound) app.unbindService(conn)
        }
    }
    BackHandler { choose(false) }
    // A non-focusable window keeps the originating voice turn in the foreground.
    Popup(alignment = Alignment.Center, properties = PopupProperties(focusable = false, usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().testTag("orion_power_scrim").background(Color.Black.copy(alpha = .56f))
                .clickable(indication = null, interactionSource = null, onClickLabel = "Fechar aviso") { choose(false) })
            Surface(Modifier.safeDrawingPadding().padding(24.dp).widthIn(max = 390.dp).fillMaxWidth()
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .semantics { paneTitle = "Energia do aparelho" },
                shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Energia do aparelho", style = MaterialTheme.typography.titleLarge)
                    Text(OrionPowerNotice.message(battery, heat, saver))
                    if (status == OrionPowerNotice.LISTENING) Text("Ouvindo sua resposta…", color = MaterialTheme.colorScheme.secondary)
                    if (status == OrionPowerNotice.UNRECOGNIZED) Text("Resposta não reconhecida. Você pode usar os botões.")
                    if (permissionDenied) Text("Para responder por voz, autorize o microfone.")
                    if (selected == null && service != null && !audioClosed && status in setOf(OrionPowerNotice.READY, OrionPowerNotice.UNRECOGNIZED))
                        TextButton(onClick = {
                            if (mic) listen() else {
                                permissionDialog(true)
                                permission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }) { Text("Responder por voz") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = selected == null, onClick = { choose(false) }) { Text("Cancelar") }
                        Button(enabled = selected == null, onClick = { choose(true) }) { Text("Continuar") }
                    }
                }
            }
        }
    }
}

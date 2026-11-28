package network.orion.app.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import network.orion.voice.service.OrionAmbientListening
import network.orion.voice.service.OrionAmbientListeningState

@Composable
internal fun orionAmbientStatus(activity: ComponentActivity): OrionAmbientListeningState {
    var status by remember { mutableStateOf(OrionAmbientListeningState.WAITING) }
    LaunchedEffect(activity) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                status = withContext(Dispatchers.IO) { OrionAmbientListening.status(activity) }
                delay(1_000)
            }
        }
    }
    return status
}

@Composable
internal fun OrionAmbientControls(activity: ComponentActivity) {
    val status = orionAmbientStatus(activity)
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf(false) }
    var changeFailed by remember { mutableStateOf(false) }

    fun change(allow: Boolean) {
        updating = true
        scope.launch {
            try {
                changeFailed = if (allow) !OrionAmbientListening.allow(activity) else !OrionAmbientListening.pause(activity)
                if (allow && !changeFailed && activity.hasWindowFocus()) OrionAmbientListening.startIfAllowed(activity)
            } finally {
                updating = false
            }
        }
    }

    val requestMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) change(allow = true)
    }
    fun requestAccess() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            change(allow = true)
        else requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    HorizontalDivider()
    Text("Escuta ambiental · qualificação")
    Text(status.label())
    when (status) {
        OrionAmbientListeningState.DISCLOSURE_REQUIRED -> {
            Text("O microfone pode captar fala com a tela apagada quando o O.R.I.O.N. é o assistente do Android. " +
                "A análise é local e o áudio é descartado. O texto só é guardado se você ativar o histórico de transcrições.")
            OutlinedButton(onClick = ::requestAccess, enabled = !updating) { Text("Autorizar escuta ambiental") }
        }
        OrionAmbientListeningState.MICROPHONE_PERMISSION_REQUIRED ->
            OutlinedButton(onClick = ::requestAccess, enabled = !updating) { Text("Permitir microfone") }
        OrionAmbientListeningState.PAUSED ->
            OutlinedButton(onClick = ::requestAccess, enabled = !updating) { Text("Retomar escuta") }
        else -> OutlinedButton(onClick = { change(allow = false) }, enabled = !updating) { Text("Pausar escuta") }
    }
    if (changeFailed) Text("Não foi possível atualizar a escuta ambiental.")
}

internal fun OrionAmbientListeningState.label() = when (this) {
    OrionAmbientListeningState.DISCLOSURE_REQUIRED -> "Aguardando autorização para escuta ambiental"
    OrionAmbientListeningState.PAUSED -> "Pausada"
    OrionAmbientListeningState.MICROPHONE_PERMISSION_REQUIRED -> "Aguardando permissão de microfone"
    OrionAmbientListeningState.ASSISTANT_REQUIRED -> "Aguardando a seleção do O.R.I.O.N. como assistente"
    OrionAmbientListeningState.WAITING -> "Aguardando sinal de captura do Android"
    OrionAmbientListeningState.CAPTURING -> "Microfone ativo"
    OrionAmbientListeningState.SILENCED -> "Microfone silenciado pelo Android"
    OrionAmbientListeningState.INTERACTIVE_VOICE -> "Em pausa durante a conversa"
}

package network.orion.app.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import network.orion.feature.home.*
import network.orion.voice.service.OrionVoiceSessionState

private const val exampleText = "Me lembra de buscar o amplificador amanhã às 18h."
private val exampleWords = exampleText.split(" ")
private val exampleAccents = floatArrayOf(.38f, .78f, .24f, .68f, .23f, .94f, .69f, .31f, .81f)

private class VoiceAction(
    val text: String,
    val icon: OrionGlyph,
    val click: () -> Unit,
    val enabled: Boolean = true,
)

@Composable
internal fun OrionVoicePresencePage(
    state: OrionVoiceSessionState?,
    awaiting: Boolean,
    denied: Boolean,
    available: Boolean,
    notice: String?,
    transcript: String?,
    reply: String?,
    hasReview: Boolean,
    volume: Float,
    listen: () -> Unit,
    finish: () -> Unit,
    stop: () -> Unit,
    cancel: () -> Unit,
    write: () -> Unit,
    submit: (String) -> Unit,
    review: () -> Unit,
    reviewBusy: Boolean = false,
) {
    var example by remember { mutableStateOf(false) }
    var reviewingExample by remember { mutableStateOf(false) }
    var word by remember { mutableIntStateOf(0) }
    var edited by
        remember(transcript, reviewingExample) {
            mutableStateOf(if (reviewingExample) exampleText else transcript.orEmpty())
        }
    fun beginExample() {
        stop()
        word = 0
        example = true
        reviewingExample = false
    }
    fun endExample() {
        example = false
        reviewingExample = true
    }
    LaunchedEffect(example) {
        if (example) {
            while (word < exampleWords.size + 2) {
                delay(240)
                word++
            }
            endExample()
        }
    }
    val listening = state == OrionVoiceSessionState.LISTENING
    val working =
        state in
            listOf(OrionVoiceSessionState.TRANSCRIBING, OrionVoiceSessionState.WAITING_FOR_CORE)
    val waiting = awaiting || state == OrionVoiceSessionState.CONNECTING
    val answered = state == OrionVoiceSessionState.SUCCEEDED && reply != null && !hasReview
    val reviewing =
        reviewingExample ||
            hasReview ||
            (!answered && state == OrionVoiceSessionState.SUCCEEDED && transcript != null)
    val mode =
        when {
            example -> "example"
            reviewing -> "review"
            listening -> "record"
            waiting -> "waiting"
            working -> "thinking"
            answered || state == OrionVoiceSessionState.SPEAKING -> "answer"
            !available || denied || state?.terminal == true -> "unavailable"
            else -> "idle"
        }
    val sample = VoiceAction("Usar exemplo", OrionGlyph.PLAY, ::beginExample)
    val writing = VoiceAction("Escrever", OrionGlyph.PEN, write)
    val retry =
        VoiceAction(
            "Falar de novo",
            OrionGlyph.MIC,
            {
                example = false
                reviewingExample = false
                listen()
            },
            available,
        )
    val status: String
    val title: String
    val note: String
    val primary: VoiceAction
    var secondary: VoiceAction? = null
    val posture: OrionPresencePosture
    when (mode) {
        "example" -> {
            status = "Fala de exemplo · microfone desligado"
            title = "Estou ouvindo."
            note = exampleWords.take(word + 1).joinToString(" ")
            posture = OrionPresencePosture.LISTENING
            primary = VoiceAction("Concluir exemplo", OrionGlyph.CHECK, ::endExample)
        }
        "review" -> {
            status = if (reviewingExample) "Texto de exemplo" else "Transcrição local"
            title = "Foi isso?"
            note =
                if (!reviewingExample && notice != null) notice
                else if (!reviewingExample && hasReview && reply != null) reply
                else "Ajuste o texto antes de continuar."
            posture = OrionPresencePosture.REVIEW
            primary =
                VoiceAction(
                    "Continuar",
                    OrionGlyph.ARROW,
                    {
                        if (!reviewingExample && hasReview && edited == transcript) review()
                        else submit(edited.trim())
                    },
                    edited.isNotBlank() && !reviewBusy,
                )
            secondary = retry
        }
        "idle" -> {
            status = "Microfone desligado"
            title = "Pode falar."
            note = "Toque em Falar para abrir o microfone."
            posture = OrionPresencePosture.IDLE
            primary = VoiceAction("Falar", OrionGlyph.MIC, listen)
            secondary = writing
        }
        "record" -> {
            status = "Microfone ligado"
            title = "Estou ouvindo."
            note = "Uma pausa de 3 segundos encerra a fala."
            posture = OrionPresencePosture.LISTENING
            primary = VoiceAction("Concluir fala", OrionGlyph.STOP, finish)
            secondary = sample
        }
        "thinking" -> {
            status = "Microfone desligado"
            title =
                if (state == OrionVoiceSessionState.TRANSCRIBING) "Transcrevendo."
                else "Um instante."
            note = notice.orEmpty()
            posture = OrionPresencePosture.WAITING
            primary = VoiceAction("Cancelar", OrionGlyph.CLOSE, cancel)
        }
        "answer" -> {
            status = "O.R.I.O.N."
            title = "Por aqui."
            note = reply.orEmpty()
            posture = OrionPresencePosture.READING
            primary = retry
            secondary = writing
        }
        "unavailable" -> {
            status = "Microfone desligado"
            title = if (transcript != null) "Ouvi seu pedido." else "Seguimos por aqui."
            posture = OrionPresencePosture.UNAVAILABLE
            note =
                when {
                    denied ->
                        "O Android não liberou o microfone. Use uma fala de exemplo ou escreva seu pedido."
                    !available ->
                        "O modelo de voz está indisponível. Use uma fala de exemplo ou escreva seu pedido."
                    else -> notice ?: "Tente falar de novo ou escreva seu pedido."
                }
            primary = if (available && !denied) retry else sample
            secondary = writing
        }
        else -> {
            status = if (awaiting) "Aguardando permissão" else "Abrindo o microfone"
            title = "Abra o microfone."
            note =
                if (awaiting)
                    "Autorize o uso do microfone no Android ou experimente uma fala de exemplo."
                else ""
            posture = OrionPresencePosture.WAITING
            primary = sample
            secondary = writing
        }
    }
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxSize().orionPresenceBackground().safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val width = maxWidth.value
        val height = maxHeight
        val compact = maxHeight < 480.dp
        val short = maxHeight <= 620.dp
        Column(
            Modifier.widthIn(max = 600.dp)
                .fillMaxSize()
                .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.widthIn(max = 530.dp)
                    .fillMaxWidth()
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        top = if (short) 9.dp else 19.dp,
                        bottom = 8.dp,
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OrionWordmark()
                OrionPrototypeButton("Cancelar", cancel, OrionGlyph.CLOSE)
            }
            OrionPresence(
                Modifier.fillMaxWidth()
                    .then(
                        if (compact) Modifier.height(if (reviewing) 75.dp else 125.dp)
                        else Modifier.weight(1f)
                    ),
                posture = posture,
                volume = if (example) exampleAccents.getOrElse(word) { 0f } else volume,
            )
            Column(
                Modifier.widthIn(max = 530.dp)
                    .fillMaxWidth()
                    .padding(start = 25.dp, end = 25.dp, top = 12.dp)
            ) {
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    OrionStatus(status, listening || example)
                    Spacer(Modifier.height(10.dp))
                    val size = (width * .082f).coerceIn(30f, 48f)
                    Text(
                        title,
                        Modifier.orionLineBox(size * 1.07f).semantics { heading() },
                        style = OrionTextStyle(size, 570, size * 1.07f, -size * .05f),
                    )
                }
                if (note.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    val noteSize = if (example) (width * .046f).coerceIn(17f, 22f) else 14f
                    Text(
                        note,
                        Modifier.then(
                            if (example) Modifier.heightIn(min = (noteSize * 2.9f).dp)
                            else Modifier.heightIn(max = height * .27f).verticalScroll(rememberScrollState())
                        ),
                        color = if (example) c.tertiary else c.onSurfaceVariant,
                        style = OrionTextStyle(noteSize, 450, noteSize * 1.45f),
                    )
                }
                if (!reviewing && !transcript.isNullOrBlank() && mode in listOf("thinking", "answer", "unavailable")) {
                    Spacer(Modifier.height(13.dp))
                    Text("Você disse", style = OrionTextStyle(13f, 450, 17f), color = c.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(transcript, Modifier.heightIn(max = height * .16f).verticalScroll(rememberScrollState()),
                        style = OrionTextStyle(16f, 450, 23.2f), color = c.onBackground)
                }
                if (reviewing) {
                    Spacer(Modifier.height(13.dp))
                    Text(
                        "Seu pedido",
                        style = OrionTextStyle(13f, 450, 17f),
                        color = c.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    BasicTextField(
                        edited,
                        { if (it.length <= 1200) edited = it },
                        Modifier.fillMaxWidth()
                            .heightIn(min = 70.dp, max = 165.dp)
                            .border(1.dp, c.outline, RoundedCornerShape(8.dp))
                            .background(c.surface, RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .semantics { contentDescription = "Seu pedido" },
                        textStyle = OrionTextStyle(16f, 450, 23.2f).copy(color = c.onSurface),
                        cursorBrush = SolidColor(c.onSurface),
                    )
                }
            }
            Row(
                Modifier.widthIn(max = 530.dp)
                    .fillMaxWidth()
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        top = if (short) 15.dp else 23.dp,
                        bottom = if (short) 16.dp else 30.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OrionPrototypeButton(
                    primary.text,
                    primary.click,
                    primary.icon,
                    Modifier.weight(1f),
                    primary = true,
                    action = true,
                    enabled = primary.enabled,
                )
                secondary?.let {
                    OrionPrototypeButton(
                        it.text,
                        it.click,
                        it.icon,
                        Modifier.weight(1f),
                        action = true,
                        enabled = it.enabled,
                    )
                }
            }
        }
    }
}

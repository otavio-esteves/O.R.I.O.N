package network.orion.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import network.orion.core.orchestrator.chat.*
import network.orion.core.orchestrator.memories.MemoryGateway
import network.orion.core.orchestrator.tasks.TaskOperation
import network.orion.feature.home.*

private val writingExamples =
    listOf(
        "Guarde que o gravador está na segunda gaveta",
        "Onde guardei o gravador?",
        "Me lembra de buscar os negativos amanhã às 9h",
    )

/**
 * The current draft and live session belong to the Activity. Saved conversations require a separate
 * action.
 */
@Composable
fun ChatScreen(
    controller: OrionChatController,
    recoveryVersion: Instant? = null,
    memory: MemoryGateway? = null,
    modelSetup: (@Composable () -> Unit)? = null,
    initialDraft: String = "",
    onDraftChanged: (String) -> Unit = {},
    onPrepareDraft: (String) -> Boolean = { false },
    onHome: () -> Unit = {},
    presence:
        (@Composable
        (reading: Boolean, reviewing: Boolean, working: Boolean, edits: Int) -> Unit)? =
        null,
) {
    val state by controller.state.collectAsState()
    var input by remember { mutableStateOf(initialDraft) }
    var inputError by remember { mutableStateOf<String?>(null) }
    var oversizedEditRejected by remember { mutableStateOf(false) }
    var edits by remember { mutableIntStateOf(0) }
    var editorFocused by remember { mutableStateOf(false) }
    var editorVersion by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var revealResult by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val editorFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    fun send() {
        if (oversizedEditRejected) return
        if (!state.busy && OrionChatInputPolicy.validate(input) == null && onPrepareDraft(input)) {
            revealResult = true
            editorVersion++
            inputError = null
            input = ""
            onDraftChanged("")
            focus.clearFocus()
            keyboard?.hide()
            return
        }
        when (val result = controller.send(input)) {
            OrionChatAdmission.Accepted -> {
                revealResult = true
                editorVersion++
                input = ""
                onDraftChanged("")
                inputError = null
                focus.clearFocus()
                keyboard?.hide()
            }
            is OrionChatAdmission.Rejected -> inputError = result.reason.message
            OrionChatAdmission.Busy -> inputError = "Aguarde o envio em andamento."
            OrionChatAdmission.Closed ->
                inputError = "Esta sessão foi encerrada. Abra o chat novamente."
        }
    }

    LaunchedEffect(controller, recoveryVersion) { controller.refresh() }
    LaunchedEffect(revealResult, state.busy, state.turns.lastOrNull()?.id, state.notice) {
        if (revealResult && !state.busy) {
            listState.requestScrollToItem(0)
            revealResult = false
        }
    }
    val reading = state.turns.lastOrNull()?.user == false && input.isEmpty() && !editorFocused
    val isEmpty = state.turns.isEmpty()
    val lastQuestion = state.turns.indexOfLast { it.user }
    val question = state.turns.getOrNull(lastQuestion)
    val answer = state.turns.drop(lastQuestion + 1).lastOrNull { !it.user }
    val awaitingAnswer = state.busy && question != null && answer == null
    val answerNotice = state.notice.takeIf { question != null && answer == null && !state.busy }
    val view = LocalView.current
    if (awaitingAnswer) DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) {
        @OptIn(ExperimentalMaterial3Api::class)
        ModalBottomSheet(
            onDismissRequest = { showHistory = false },
            containerColor = colors.surface,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Histórico da conversa", style = OrionTextStyle(26f, 550, 29f, -1.17f))
                    OrionPrototypeButton(
                        "Fechar histórico",
                        { showHistory = false },
                        OrionGlyph.CLOSE,
                        iconOnly = true,
                    )
                }
                for (turn in state.turns) {
                    HorizontalDivider(
                        Modifier.padding(vertical = 12.dp),
                        color = colors.outlineVariant,
                    )
                    TurnLabel(if (turn.user) "Você" else "O.R.I.O.N.", turn.createdAt)
                    Text(turn.text, style = OrionTextStyle(15f, 450, 21f))
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(colors.background)
            .drawWithCache {
                val gradient =
                    Brush.linearGradient(
                        listOf(colors.surfaceVariant, colors.background),
                        Offset(0f, 0f),
                        Offset(size.width * .42f, size.height),
                    )
                val glow =
                    Brush.radialGradient(
                        listOf(colors.tertiary.copy(alpha = .08f), Color.Transparent),
                        Offset(size.width * .96f, size.height * .29f),
                        radius = (size.width * .51f).coerceAtLeast(1f),
                    )
                onDrawBehind {
                    if (colors.background != Color.Black) {
                        drawRect(gradient)
                        drawRect(glow)
                    }
                }
            }
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val viewport = maxHeight
        val width = maxWidth.value
        val side = (width * .06f).coerceIn(22f, 40f).dp
        val short = viewport <= 660.dp
        val artHeight =
            when {
                short -> 89.dp
                isEmpty -> (viewport * .24f).coerceIn(146.dp, 220.dp)
                else -> (viewport * .16f).coerceIn(90.dp, 160.dp)
            }
        LazyColumn(
            Modifier.widthIn(max = 750.dp).fillMaxSize().testTag("orion_chat").semantics {
                stateDescription = if (state.busy) "Chat processando" else "Chat disponível"
            },
            state = listState,
        ) {
            item(key = "conversation") {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = viewport),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = side, end = side, top = 12.dp, bottom = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OrionPrototypeButton("Início", onHome, OrionGlyph.BACK)
                            if (isEmpty)
                                Text("O.R.I.O.N.", style = OrionTextStyle(13f, 650, 17f, 1.69f))
                            else
                                OrionPrototypeButton(
                                    "Histórico",
                                    { showHistory = true },
                                    OrionGlyph.CLOCK,
                                )
                        }
                        Spacer(
                            Modifier.height(
                                if (short) 13.dp else (viewport * .041f).coerceIn(20.dp, 46.dp)
                            )
                        )
                        if (isEmpty) {
                            val size = (width * .065f).coerceIn(30f, 38f)
                            Text(
                                "Por escrito",
                                Modifier.padding(horizontal = side).orionLineBox(size * 1.13f).semantics { heading() },
                                style = OrionTextStyle(size, 620, size * 1.13f, -size * .038f),
                            )
                        } else if (question != null)
                            Column(Modifier.padding(horizontal = side)) {
                                TurnLabel("Você", question.createdAt)
                                Spacer(Modifier.height(8.dp))
                                val size = (width * .053f).coerceIn(21f, 31f)
                                Text(
                                    question.text,
                                    style = OrionTextStyle(size, 470, size * 1.19f, -size * .036f),
                                )
                            }
                        Spacer(Modifier.height(if (short) 4.dp else if (isEmpty) 12.dp else 7.dp))
                        Box(Modifier.fillMaxWidth().height(artHeight)) {
                            presence?.invoke(reading, answer?.proposal != null, state.busy, edits)
                        }
                        Spacer(Modifier.height(if (short) 4.dp else if (isEmpty) 5.dp else 7.dp))
                        if (!isEmpty)
                            Column(Modifier.padding(horizontal = side)) {
                                if (answer != null || state.draft.isNotEmpty()) {
                                    TurnLabel("O.R.I.O.N.", answer?.createdAt)
                                    Spacer(Modifier.height(8.dp))
                                    val body = answer?.text ?: state.draft
                                    val long = body.length > 75
                                    val size =
                                        if (long) (width * .053f).coerceIn(21f, 30f)
                                        else (width * .074f).coerceIn(28f, 40f)
                                    Text(
                                        body,
                                        Modifier.then(
                                                if (answer == null)
                                                    Modifier.testTag("orion_chat_stream")
                                                else Modifier
                                            )
                                            .semantics { liveRegion = LiveRegionMode.Polite },
                                        style =
                                            OrionTextStyle(
                                                size,
                                                if (long) 520 else 620,
                                                size * if (long) 1.32f else 1.13f,
                                                -size * if (long) .023f else .038f,
                                            ),
                                    )
                                    if (answer?.proposal != null)
                                        OutlinedButton(
                                            shape = MaterialTheme.shapes.small,
                                            enabled = !state.busy,
                                            onClick = { controller.prepare(answer.id) },
                                        ) {
                                            Text("Preparar tarefa sugerida")
                                        }
                                } else
                                    Text(
                                        when {
                                            awaitingAnswer && state.cortex == "Gerando" -> "Preparando a resposta no aparelho…"
                                            awaitingAnswer -> "Processando seu pedido…"
                                            answerNotice != null -> answerNotice
                                            else -> "Mensagem enviada."
                                        },
                                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        style = OrionTextStyle(12f, 540, 15f),
                                        color = colors.onSurfaceVariant,
                                    )
                            }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = side)) {
                        if (isEmpty) {
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "Começar com um rascunho",
                                style = OrionTextStyle(12f, 540, 15.6f, .18f),
                                color = colors.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(7.dp))
                            for (example in writingExamples) Column {
                                HorizontalDivider(color = colors.outlineVariant)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .heightIn(min = 43.dp)
                                        .clickable(role = Role.Button) {
                                            input = example
                                            onDraftChanged(example)
                                            edits++
                                            editorFocus.requestFocus()
                                        }
                                        .padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        example,
                                        Modifier.weight(1f),
                                        style = OrionTextStyle(15f, 450, 18.75f),
                                    )
                                    OrionGlyphIcon(OrionGlyph.PEN, 15.dp, colors.tertiary)
                                }
                            }
                        }
                        if (inputError == null && answerNotice == null)
                            state.notice?.let {
                                Text(
                                    it,
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        inputError?.let { message ->
                            val errorLocation = remember { BringIntoViewRequester() }
                            Text(
                                message,
                                Modifier.testTag("orion_chat_input_error")
                                    .bringIntoViewRequester(errorLocation)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                color = colors.error,
                            )
                            LaunchedEffect(message) { errorLocation.bringIntoView() }
                        }
                        Spacer(Modifier.height(if (short) 10.dp else 18.dp))
                        Row(
                            Modifier.fillMaxWidth()
                                .border(
                                    1.dp,
                                    if (editorFocused) colors.tertiary else colors.outline,
                                    RoundedCornerShape(12.dp),
                                )
                                .background(colors.surface, RoundedCornerShape(12.dp))
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            val version = editorVersion
                            key(version) {
                                BasicTextField(
                                    input,
                                    onValueChange = edit@{ edited ->
                                            if (version != editorVersion) return@edit
                                            if (oversizedEditRejected && edited == input)
                                                return@edit
                                            val error = OrionChatInputPolicy.validate(edited)
                                            oversizedEditRejected =
                                                error == OrionChatInputError.INPUT_TOO_LARGE
                                            if (!oversizedEditRejected && input != edited) {
                                                input = edited
                                                onDraftChanged(edited)
                                                edits++
                                            }
                                            inputError =
                                                error
                                                    ?.takeUnless {
                                                        it == OrionChatInputError.EMPTY_INPUT
                                                    }
                                                    ?.message
                                        },
                                    modifier =
                                        Modifier.weight(1f)
                                            .heightIn(min = 42.dp, max = 114.dp)
                                            .focusRequester(editorFocus)
                                            .onFocusChanged { editorFocused = it.isFocused }
                                            .testTag("orion_chat_input")
                                            .semantics { contentDescription = "Sua mensagem" },
                                    enabled = !state.busy,
                                    maxLines = 4,
                                    textStyle =
                                        OrionTextStyle(16f, 450, 22f)
                                            .copy(color = colors.onSurface),
                                    cursorBrush = SolidColor(colors.onSurface),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = { if (input.isNotBlank()) send() }),
                                    decorationBox = { inner ->
                                        Box(
                                            Modifier.padding(
                                                start = 9.dp,
                                                end = 4.dp,
                                                top = 10.dp,
                                                bottom = 8.dp,
                                            )
                                        ) {
                                            if (input.isEmpty())
                                                Text(
                                                    if (isEmpty) "Escreva ao Orion…"
                                                    else "Continuar a conversa…",
                                                    style = OrionTextStyle(16f, 450, 22f),
                                                    color = colors.onSurfaceVariant,
                                                )
                                            inner()
                                        }
                                    },
                                )
                            }
                            OrionPrototypeButton(
                                "Enviar mensagem",
                                ::send,
                                OrionGlyph.SEND,
                                iconOnly = true,
                                primary = true,
                                enabled =
                                    input.isNotBlank() && !state.busy && !oversizedEditRejected,
                            )
                        }
                        if (oversizedEditRejected && OrionChatInputPolicy.validate(input) == null)
                            TextButton(
                                enabled = !state.busy,
                                onClick = {
                                    oversizedEditRejected = false
                                    inputError = null
                                },
                            ) {
                                Text("Usar rascunho anterior")
                            }
                        if (
                            state.busy &&
                                state.cortex in setOf("Gerando", "Verificando disponibilidade")
                        )
                            TextButton(onClick = controller::cancel) { Text("Cancelar") }
                        if (state.canRetry && !state.busy)
                            TextButton(
                                onClick = {
                                    revealResult = true
                                    controller.retryInference()
                                }
                            ) {
                                Text("Tentar inferência novamente")
                            }
                        Spacer(Modifier.height(if (short) 10.dp else 17.dp))
                    }
                }
            }
            items(state.pending, key = { "pending/" + it.actionId }) { action ->
                OrionPanel(Modifier.padding(horizontal = side, vertical = 6.dp).testTag("orion_chat_confirmation")) {
                    Text(
                        when (action.operation) {
                            TaskOperation.CREATE -> "Criar esta tarefa?"
                            TaskOperation.COMPLETE -> "Concluir esta tarefa?"
                            TaskOperation.CANCEL -> "Cancelar esta tarefa?"
                        },
                        style = typography.titleMedium,
                    )
                    Text(action.title ?: "Conteúdo indisponível. Atualize o pedido.")
                    Button(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small,
                        onClick = { controller.confirm(action.actionId, action.version) },
                        enabled = !state.busy && action.title != null,
                    ) {
                        Text(
                            when (action.operation) {
                                TaskOperation.CREATE -> "Confirmar criação"
                                TaskOperation.COMPLETE -> "Confirmar conclusão"
                                TaskOperation.CANCEL -> "Confirmar cancelamento"
                            }
                        )
                    }
                    TextButton(
                        onClick = { controller.dismiss(action.actionId, action.version) },
                        enabled = !state.busy,
                    ) {
                        Text("Descartar pedido")
                    }
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = side)) {
                    HorizontalDivider(color = colors.outlineVariant)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Cortex: " + state.cortex,
                            Modifier.testTag("orion_chat_cortex")
                                .align(Alignment.CenterVertically)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        TextButton(onClick = controller::refresh, enabled = !state.busy) {
                            Text("Atualizar pedidos")
                        }
                    }
                    if (modelSetup != null) modelSetup()
                }
            }
            if (memory != null)
                item {
                    Box(Modifier.fillMaxWidth().padding(start = side, end = side, bottom = 16.dp)) {
                        ConversationHistory(
                            controller,
                            memory,
                            state.busy,
                            state.turns.any { it.archiveId == null },
                        )
                    }
                }
        }
    }
}

private val turnStamp = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm")

@Composable
private fun TurnLabel(speaker: String, at: Instant?) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(speaker, style = OrionTextStyle(12f, 540, 15f, .3f), color = muted)
        if (at != null)
            Text(
                at.atZone(ZoneId.systemDefault()).format(turnStamp),
                style = OrionTextStyle(11f, 450, 14.85f),
                color = muted,
            )
    }
}

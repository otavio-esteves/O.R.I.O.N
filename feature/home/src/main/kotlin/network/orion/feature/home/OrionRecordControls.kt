package network.orion.feature.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val orionRecordStamp = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm", Locale.forLanguageTag("pt-BR"))

@Composable
fun OrionCreatedAt(at: Instant?, label: String) {
    if (at != null) {
        Text("$label ${at.atZone(ZoneId.systemDefault()).format(orionRecordStamp)}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The caller binds these choices to the exact pending request displayed to the user. */
@Composable
fun OrionConfirmationBranch(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    enabled: Boolean,
    confirmDescription: String = "Confirmar cancelamento",
    dismissDescription: String = "Descartar pedido",
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .45f
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(reveal) { reveal.animateTo(1f, tween(170)) }
    Box {
        Spacer(Modifier.padding(start = 12.dp).size(10.dp, 23.dp).drawWithCache {
            val bend = 7.dp.toPx()
            val path = Path().apply {
                moveTo(0f, 0f); lineTo(0f, size.height - bend)
                quadraticTo(0f, size.height, bend, size.height); lineTo(size.width, size.height)
            }
            val stroke = Stroke(width = 1.dp.toPx())
            onDrawBehind {
                clipRect(bottom = size.height * reveal.value) { drawPath(path, colors.onSurfaceVariant, style = stroke) }
            }
        })
        Column(Modifier.padding(start = 28.dp, top = 14.dp).graphicsLayer {
            translationY = (1f - reveal.value) * -3.dp.toPx()
            alpha = .7f + .3f * reveal.value
        }) {
            Text("Certeza?", style = MaterialTheme.typography.labelLarge, fontSize = 14.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(3.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (positive in listOf(false, true)) {
                    val ink = if (positive) (if (dark) Color(0xFFA4E5BD) else Color(0xFF275C42))
                        else (if (dark) Color(0xFFFFB4AA) else Color(0xFF913D32))
                    val fill = if (positive) (if (dark) Color(0xFF20372D) else Color(0xFFE4F1E7))
                        else (if (dark) Color(0xFF382827) else Color(0xFFFAEAE5))
                    val line = if (positive) (if (dark) Color(0xFF719D83) else Color(0xFF71927C))
                        else (if (dark) Color(0xFFB17E74) else Color(0xFFAE776B))
                    val shape = RoundedCornerShape(8.dp)
                    val label = if (positive) confirmDescription else dismissDescription
                    Box(Modifier.size(44.dp).clip(shape).clickable(enabled, role = Role.Button,
                        onClick = if (positive) onConfirm else onDismiss).semantics { contentDescription = label }
                        .padding(4.dp).background(fill, shape).border(1.dp, line, shape), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(17.dp)) {
                            val a = Offset(size.width * .23f, size.height * .26f)
                            val b = Offset(size.width * .77f, size.height * .74f)
                            val width = 1.65.dp.toPx()
                            if (positive) {
                                val joint = Offset(size.width * .4f, size.height * .71f)
                                drawLine(ink, Offset(size.width * .13f, size.height * .48f), joint, width, StrokeCap.Round)
                                drawLine(ink, joint, Offset(size.width * .86f, size.height * .25f), width, StrokeCap.Round)
                            } else {
                                drawLine(ink, a, b, width, StrokeCap.Round)
                                drawLine(ink, Offset(b.x, a.y), Offset(a.x, b.y), width, StrokeCap.Round)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Immutable projection of the exact, readable pending action shown for a creation request. */
class OrionFormConfirmation(val id: UUID, val version: Long, val summary: String) {
    override fun toString() = "OrionFormConfirmation(<redacted>)"
}

enum class OrionFormAdmission { QUEUED, REJECTED, UNAVAILABLE }
enum class OrionFormOutcome { APPLIED, QUEUED, REJECTED, UNAVAILABLE }

/**
 * The editable draft is ephemeral. Only a submitted target's opaque ID survives recreation.
 * Reading a recovered preview never submits or confirms an operation.
 */
@Composable
fun OrionCommandForm(
    name: String,
    submitLabel: String,
    subjectLabel: String,
    subject: String,
    onSubjectChange: (String) -> Unit,
    sourcePhrase: String?,
    valid: Boolean,
    onClose: () -> Unit,
    onCreated: (UUID) -> Unit,
    create: suspend (target: UUID, key: UUID, trace: UUID) -> OrionFormAdmission,
    findConfirmation: suspend (UUID) -> OrionFormConfirmation?,
    confirm: suspend (OrionFormConfirmation) -> OrionFormOutcome,
    dismiss: suspend (OrionFormConfirmation) -> OrionFormOutcome,
    modifier: Modifier = Modifier,
    pendingTargetId: UUID? = null,
    invalidMessage: String = "Dê um nome antes de confirmar.",
    lines: Int = 2,
    beforeSubject: (@Composable () -> Unit)? = null,
    afterSubject: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var requestedId by rememberSaveable(pendingTargetId) { mutableStateOf(pendingTargetId?.toString()) }
    var preview by remember { mutableStateOf<OrionFormConfirmation?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val reload by rememberUpdatedState(findConfirmation)

    suspend fun refresh(target: UUID) {
        preview = reload(target)
        message = if (preview == null) "O pedido ainda não está disponível para confirmação. Consulte novamente." else null
    }
    fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Não foi possível consultar o pedido. Verifique seu estado antes de continuar." }
            finally { busy = false }
        }
    }
    LaunchedEffect(pendingTargetId) {
        requestedId?.let { id ->
            busy = true
            try { refresh(UUID.fromString(id)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Não foi possível consultar o pedido." }
            finally { busy = false }
        }
    }
    val bound = preview
    val waiting = requestedId != null
    BoxWithConstraints(modifier.fillMaxSize()) {
        val viewport = maxHeight
        val compact = viewport < 595.dp
        val headingSize = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * .065f).coerceIn(30f, 38f)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport)) {
            Spacer(Modifier.height(if (compact) 16.dp else 28.dp))
            Text("Revisar $name", Modifier.orionLineBox(headingSize * 1.13f).semantics { heading() },
                style = OrionTextStyle(headingSize, 620, headingSize * 1.13f, -headingSize * .038f))
            if (!sourcePhrase.isNullOrBlank() && !waiting) {
                Spacer(Modifier.height(if (compact) 6.dp else 11.dp))
                Text("“$sourcePhrase”", style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp,
                    lineHeight = 21.sp, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(if (compact) 16.dp else 23.dp))
            if (!waiting) {
                beforeSubject?.let { it(); Spacer(Modifier.height(if (compact) 13.dp else 21.dp)) }
                OrionCommandSubject(subjectLabel, subject, onSubjectChange, lines, enabled = !busy)
                afterSubject?.invoke()
            } else if (bound != null) {
                Text("Aguardando sua confirmação", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(bound.summary, Modifier.fillMaxWidth().testTag("orion_bound_summary"),
                    style = MaterialTheme.typography.titleMedium)
            }
            message?.let {
                Spacer(Modifier.height(13.dp))
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.width(2.dp).fillMaxHeight().background(colors.secondary))
                    Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurface)
                }
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(if (compact) 12.dp else 20.dp))
            Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("orion_command_submit"),
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp),
                shape = RoundedCornerShape(8.dp), enabled = !busy, onClick = {
                    if (!waiting && !valid) {
                        message = invalidMessage
                        return@Button
                    }
                    focus.clearFocus()
                    val target = requestedId?.let(UUID::fromString)
                    work {
                        if (target == null) {
                            val id = UUID.randomUUID()
                            requestedId = id.toString()
                            message = null
                            when (create(id, UUID.randomUUID(), UUID.randomUUID())) {
                                OrionFormAdmission.QUEUED -> refresh(id)
                                OrionFormAdmission.REJECTED -> {
                                    requestedId = null
                                    message = "Revise os campos antes de confirmar."
                                }
                                OrionFormAdmission.UNAVAILABLE -> {
                                    message = "O serviço está indisponível. Consulte o estado do pedido."
                                    preview = reload(id)
                                }
                            }
                        } else if (bound == null) refresh(target)
                        else when (confirm(bound)) {
                            OrionFormOutcome.APPLIED -> {
                                preview = null
                                message = "Pedido confirmado."
                                onCreated(target)
                            }
                            OrionFormOutcome.QUEUED -> {
                                preview = null
                                message = "Confirmação recebida. Acompanhe o resultado no Arquivo."
                            }
                            OrionFormOutcome.REJECTED -> {
                                refresh(target)
                                message = "O pedido mudou ou expirou. Verifique a revisão atual."
                            }
                            OrionFormOutcome.UNAVAILABLE -> message = "Confirmação indisponível. Consulte novamente."
                        }
                    }
                }) {
                Text(if (!waiting) submitLabel else if (bound == null) "Consultar pedido" else "Confirmar criação",
                    fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(9.dp))
                OrionCommandCheck()
            }
            TextButton(modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 44.dp), enabled = !busy,
                onClick = {
                    if (bound == null) onClose()
                    else work {
                        when (dismiss(bound)) {
                            OrionFormOutcome.APPLIED -> onClose()
                            OrionFormOutcome.QUEUED -> {
                                preview = null
                                message = "Descarte recebido. Acompanhe o resultado no Arquivo."
                            }
                            else -> { preview = null; message = "Consulte o estado do pedido antes de descartá-lo." }
                        }
                    }
                }) { Text(if (!waiting) "Descartar rascunho" else if (bound != null) "Descartar pedido" else "Voltar ao arquivo",
                    fontSize = 14.sp, color = colors.onSurfaceVariant) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun OrionCommandCheck() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(19.dp)) {
        val stroke = 1.65.dp.toPx()
        val middle = Offset(size.width * .40f, size.height * .71f)
        drawLine(color, Offset(size.width * .13f, size.height * .48f), middle, stroke, StrokeCap.Round)
        drawLine(color, middle, Offset(size.width * .86f, size.height * .25f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun OrionCommandSubject(label: String, value: String, onChange: (String) -> Unit, lines: Int, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Icon(painterResource(R.drawable.orion_write), contentDescription = null, modifier = Modifier.size(14.dp),
            tint = colors.onSurfaceVariant)
    }
    Spacer(Modifier.height(6.dp))
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(value = value, onValueChange = onChange, enabled = enabled,
        modifier = Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outline, shape)
            .padding(horizontal = 11.dp, vertical = 9.dp).semantics { contentDescription = label },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface, fontSize = 17.sp,
            lineHeight = 24.sp, letterSpacing = (-.2).sp), minLines = lines,
        cursorBrush = SolidColor(colors.primary))
}

@Composable
fun OrionDurationPlate(hours: String, minutes: String, seconds: String, onHours: (String) -> Unit,
    onMinutes: (String) -> Unit, onSeconds: (String) -> Unit) {
    val ink = Color(0xFFFFFAF4)
    Text("Duração", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.inversePrimary)
        .padding(horizontal = 14.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(Triple("Horas", hours, onHours), Triple("Minutos", minutes, onMinutes), Triple("Segundos", seconds, onSeconds))
            .forEachIndexed { index, (unit, value, change) ->
                if (index > 0) Box(Modifier.size(1.dp, 58.dp).background(ink.copy(alpha = .64f)))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    BasicTextField(value, { if (it.all { ch -> ch in '0'..'9' } && it.length <= if (index == 0) 4 else 2) change(it) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = unit },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                        textStyle = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, letterSpacing = (-2.2).sp,
                            textAlign = TextAlign.Center, fontWeight = FontWeight.Medium, color = ink),
                        cursorBrush = SolidColor(ink), decorationBox = { field ->
                            Box(contentAlignment = Alignment.Center) {
                                if (value.isEmpty()) Text("0", color = ink.copy(alpha = .7f), fontSize = 34.sp)
                                field()
                            }
                        })
                    Spacer(Modifier.height(5.dp))
                    Text(unit, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = ink)
                }
            }
    }
}

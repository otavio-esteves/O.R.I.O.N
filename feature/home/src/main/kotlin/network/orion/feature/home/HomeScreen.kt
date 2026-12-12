package network.orion.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

class OrionHomeEntry(
    val id: String,
    val destination: String,
    val title: String,
    val label: String,
    val createdAt: Instant?,
)

@Composable
fun HomeScreen(
    shortcuts: List<String>,
    history: List<OrionHomeEntry>?,
    onOpen: (String) -> Unit,
    onEntry: (OrionHomeEntry) -> Unit,
    onLoadMore: (() -> Unit)? = null,
    microphoneStatus: String = "Microfone desligado",
    historyCount: Int? = history?.size,
    modifier: Modifier = Modifier,
    onReviewAmbientReminder: (() -> Unit)? = null,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val settle = remember { Animatable(if (expanded) 1f else 0f) }
    val scope = rememberCoroutineScope()
    var settling by remember { mutableStateOf<Job?>(null) }
    val dragging by remember { derivedStateOf { drag != null } }
    val scrimVisible by remember { derivedStateOf { (drag ?: settle.value) > .001f } }
    fun progress() = drag ?: settle.value
    fun settleSheet(open: Boolean) {
        val from = progress()
        settling?.cancel()
        expanded = open
        settling = scope.launch {
            settle.snapTo(from)
            drag = null
            settle.animateTo(if (open) 1f else 0f, tween(245, easing = CubicBezierEasing(.2f, .72f, .22f, 1f)))
        }
    }
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    BackHandler(enabled = expanded) {
        settleSheet(false)
    }
    BoxWithConstraints(
        modifier.fillMaxSize().orionPresenceBackground().safeDrawingPadding().clipToBounds().testTag("orion_home"),
        contentAlignment = Alignment.TopCenter,
    ) {
        var headerHeight by remember { mutableStateOf(49.dp) }
        var rowHeight by remember { mutableStateOf(59.dp) }
        val viewportWidth = maxWidth.value
        val short = maxHeight <= 620.dp
        val peek =
            minOf(
                maxHeight * .46f,
                headerHeight + (if (history.isNullOrEmpty()) 0.dp else rowHeight) + 8.dp,
            )
        val contentHeight =
            rowHeight * (history?.size ?: 0).coerceAtMost(12) +
                headerHeight +
                20.dp +
                if (onLoadMore != null) 48.dp else 0.dp
        val openHeight =
            maxOf(peek, minOf(maxHeight - 65.dp, contentHeight.coerceIn(222.dp, 620.dp)))
        val travel = with(density) { (openHeight - peek).toPx() }
        val gesture = rememberDraggableState { pixels ->
            if (travel > 0) drag = (progress() - pixels / travel).coerceIn(0f, 1f)
        }
        fun dragSheet(enabled: Boolean) =
            Modifier.draggable(
                state = gesture,
                orientation = Orientation.Vertical,
                enabled = enabled,
                onDragStarted = {
                    settling?.cancel()
                    drag = progress()
                },
                onDragStopped = {
                    val threshold =
                        with(density) { (travel * .2f).coerceIn(18.dp.toPx(), 58.dp.toPx()) }
                    val moved = (progress() - if (expanded) 1f else 0f) * travel
                    settleSheet(
                        when {
                            moved > threshold -> true
                            moved < -threshold -> false
                            else -> expanded
                        })
                },
            )
        val compact = maxHeight < 480.dp || density.fontScale > 1.55f
        Column(
            Modifier.fillMaxSize()
                .padding(bottom = peek)
                .then(if (expanded) Modifier.clearAndSetSemantics {} else Modifier)
        ) {
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            ) {
                Row(
                    Modifier.widthIn(max = 530.dp)
                        .fillMaxWidth()
                        .align(Alignment.CenterHorizontally)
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
                    if ("Ajustes" in shortcuts)
                        OrionPrototypeButton(
                            "Configurações",
                            { onOpen("Ajustes") },
                            OrionGlyph.SETTINGS,
                            iconOnly = true,
                            bare = true,
                            enabled = !expanded,
                        )
                }
                OrionPresence(
                    modifier =
                        Modifier.widthIn(max = 600.dp)
                            .fillMaxWidth()
                            .align(Alignment.CenterHorizontally)
                            .then(if (compact) Modifier.height(125.dp) else Modifier.weight(1f))
                            .testTag("orion_globe"),
                    posture = OrionPresencePosture.IDLE,
                    paused = expanded || dragging || scrimVisible,
                )
                Column(
                    Modifier.widthIn(max = 530.dp)
                        .fillMaxWidth()
                        .align(Alignment.CenterHorizontally)
                        .padding(start = 25.dp, end = 25.dp, top = 12.dp)
                ) {
                    OrionStatus(microphoneStatus, false)
                    if (onReviewAmbientReminder != null) {
                        OrionPrototypeButton("Revisar lembrete da escuta", onReviewAmbientReminder,
                            OrionGlyph.CLOCK, enabled = !expanded)
                    }
                    Spacer(Modifier.height(10.dp))
                    val size =
                        if (viewportWidth >= 820f) 64f else (viewportWidth * .115f).coerceIn(43f, 63f)
                    Text(
                        "Estou aqui.",
                        style = OrionTextStyle(size, 570, size * 1.07f, -size * .047f),
                        color = colors.onBackground,
                        modifier = Modifier.orionLineBox(size * 1.07f).semantics { heading() },
                    )
                }
            }
            FlowRow(
                Modifier.widthIn(max = 530.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        top = if (short) 15.dp else 23.dp,
                        bottom = 20.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if ("Voz" in shortcuts)
                    OrionPrototypeButton(
                        "Falar",
                        { onOpen("Voz") },
                        OrionGlyph.MIC,
                        Modifier.weight(1f),
                        primary = true,
                        action = true,
                        compactInsets = true,
                        enabled = !expanded,
                    )
                if ("Chat" in shortcuts)
                    OrionPrototypeButton(
                        "Escrever",
                        { onOpen("Chat") },
                        OrionGlyph.PEN,
                        Modifier.weight(1f),
                        action = true,
                        compactInsets = true,
                        enabled = !expanded,
                    )
                OrionPrototypeButton(
                    "Arquivo",
                    { onOpen("Arquivo") },
                    OrionGlyph.LIBRARY,
                    Modifier.weight(1f),
                    action = true,
                    compactInsets = true,
                    enabled = !expanded,
                )
            }
        }
        if (scrimVisible) {
            Box(
                Modifier.fillMaxSize()
                    .drawBehind { drawRect(colors.background, alpha = .66f * progress()) }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        settleSheet(false)
                    }
                    .clearAndSetSemantics {}
            )
        }
        val listState = rememberLazyListState()
        Surface(
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = 10.dp)
                    .widthIn(max = 510.dp)
                    .fillMaxWidth()
                    .offset { IntOffset(0, (travel * (1f - progress())).roundToInt()) }
                    .height(openHeight)
                    .then(dragSheet(!expanded))
                    .testTag("orion_history_sheet")
                    .semantics { paneTitle = "Histórico" },
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            color = colors.surface,
            contentColor = colors.onSurface,
            border = null,
        ) {
            Column(
                Modifier.drawBehind {
                        val edge = 1.dp.toPx()
                        drawRoundRect(
                            colors.outlineVariant,
                            size =
                                androidx.compose.ui.geometry.Size(
                                    size.width - edge,
                                    size.height + 32.dp.toPx(),
                                ),
                            topLeft = androidx.compose.ui.geometry.Offset(edge / 2, edge / 2),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()),
                            style = Stroke(edge),
                        )
                    }
                    .padding(start = 1.dp, end = 1.dp, top = 1.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth()
                        .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                        .heightIn(min = 49.dp)
                        .then(dragSheet(expanded))
                        .clickable(
                            role = Role.Button,
                            onClickLabel =
                                if (expanded) "Recolher histórico" else "Expandir histórico",
                        ) {
                            settleSheet(!expanded)
                        }
                        .testTag("orion_history_handle")
                        .semantics { stateDescription = if (expanded) "Expandido" else "Recolhido" }
                ) {
                    Box(
                        Modifier.padding(top = 7.dp)
                            .align(Alignment.TopCenter)
                            .size(width = 31.dp, height = 3.dp)
                            .background(
                                colors.onSurfaceVariant.copy(alpha = .55f),
                                RoundedCornerShape(2.dp),
                            )
                    )
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 19.dp, end = 19.dp, top = 18.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Histórico", style = OrionTextStyle(14f, 620, 18f, -.168f))
                        if (historyCount != null)
                            Text(
                                historyCount.toString(),
                                style = OrionTextStyle(11f, 450, 13.2f, mono = true),
                                color = colors.onSurfaceVariant,
                            )
                        Spacer(Modifier.weight(1f))
                        HomeIcon(
                            R.drawable.orion_next,
                            Modifier.size(16.dp).graphicsLayer { rotationZ = -90f + 180f * progress() },
                            colors.onSurfaceVariant,
                        )
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                    userScrollEnabled = expanded,
                    contentPadding = PaddingValues(start = 15.dp, end = 15.dp, bottom = 8.dp),
                ) {
                    when {
                        history?.isEmpty() == true && expanded ->
                            item { EmptyHistory("Seus pedidos e conversas aparecem aqui.") }
                        !history.isNullOrEmpty() ->
                            items(
                                if (expanded || dragging || scrimVisible) history else history.take(1),
                                key = { it.destination + "/" + it.id },
                            ) { entry ->
                                HomeHistoryRow(
                                    entry,
                                    onEntry,
                                    if (entry === history.first())
                                        Modifier.onSizeChanged {
                                            rowHeight = with(density) { it.height.toDp() }
                                        }
                                    else Modifier,
                                )
                            }
                        else -> Unit
                    }
                    if (expanded && onLoadMore != null)
                        item { TextButton(onClick = onLoadMore) { Text("Carregar mais") } }
                }
            }
        }
    }
}

@Composable
private fun EmptyHistory(message: String) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        message,
        Modifier.padding(vertical = 16.dp, horizontal = 3.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun HomeHistoryRow(
    entry: OrionHomeEntry,
    onEntry: (OrionHomeEntry) -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        HorizontalDivider(color = colors.outlineVariant)
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { onEntry(entry) }
                .heightIn(min = 58.dp)
                .padding(horizontal = 4.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(31.dp),
                shape = MaterialTheme.shapes.small,
                color = colors.background,
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    HomeIcon(
                        destinationIcon(entry.destination),
                        Modifier.size(17.dp),
                        colors.onSurface,
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    entry.title,
                    style = OrionTextStyle(14f, 550, 18.2f, -.196f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val time = entry.createdAt?.atZone(ZoneId.systemDefault())?.format(orionRecordStamp)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(
                        entry.label,
                        style = OrionTextStyle(11f, 450, 14.85f),
                        color = colors.onSurfaceVariant,
                    )
                    if (time != null)
                        Text(
                            time,
                            style = OrionTextStyle(11f, 450, 14.85f),
                            color = colors.onSurfaceVariant,
                        )
                }
            }
            HomeIcon(R.drawable.orion_next, Modifier.size(14.dp), colors.onSurfaceVariant)
        }
    }
}

@Composable
fun OrionWordmark() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeIcon(
            R.drawable.orion_presence_mark,
            Modifier.size(25.dp, 28.dp),
            MaterialTheme.colorScheme.onBackground,
        )
        Text(
            "O.R.I.O.N.",
            style = OrionTextStyle(13f, 650, 16f, 1.56f),
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable fun OrionBackIcon() = HomeIcon(R.drawable.orion_back, Modifier.size(18.dp))

@Composable
private fun HomeIcon(id: Int, modifier: Modifier, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), contentDescription = null, modifier = modifier, tint = tint)
}

private fun destinationIcon(label: String) =
    when (label) {
        "Chat" -> R.drawable.orion_chat
        "Voz" -> R.drawable.orion_voice
        "Tarefas" -> R.drawable.orion_tasks
        "Lembretes" -> R.drawable.orion_reminders
        "Timers" -> R.drawable.orion_timers
        "Memórias" -> R.drawable.orion_memories
        else -> R.drawable.orion_activity
    }

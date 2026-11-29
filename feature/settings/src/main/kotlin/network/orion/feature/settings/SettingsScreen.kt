package network.orion.feature.settings

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.LifecycleResumeEffect
import network.orion.core.common.appearance.*
import network.orion.core.health.OrionAssistantRoleState
import network.orion.core.health.OrionHealthReport
import network.orion.core.health.OrionHealthStatus
import network.orion.core.health.OrionSubsystem
import kotlinx.coroutines.launch

private enum class Section(val label: String, val path: String) {
    INDEX("Configurações", ""),
    THEMES("Temas", "M21 12c0 2.7-1.7 4-4.2 3.2-2.4-.7-3.8.7-3 2.7.6 1.8-.4 3.1-2.4 3.1A9 9 0 1 1 21 12zM8.2 9.7a.8 .8 0 1 1-1.6 0 .8.8 0 1 1 1.6 0zM12.6 6.9a.8 .8 0 1 1-1.6 0 .8.8 0 1 1 1.6 0zM17.1 9a.8 .8 0 1 1-1.6 0 .8.8 0 1 1 1.6 0z"),
    MEMORY("Memória", "M4 3h13a2 2 0 0 1 2 2v16H6a2 2 0 0 1-2-2zM4 17h15M8 8h7"),
    ALERTS("Notificações", "M19 10a7 7 0 0 0-14 0c0 4-1 5-2 7h18c-1-2-2-3-2-7zM9.5 20a3.2 3.2 0 0 0 5 0"),
    PERMISSIONS("Permissões do app", "m12 2 8 3.5v6c0 4.6-3.8 8.4-8 10.5-4.2-2.1-8-5.9-8-10.5v-6zM8.5 11.8l2.4 2.4 4.8-5"),
    VOICE("Voz e assistente", "M9 5.5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0zM5.5 10a6.5 6.5 0 0 0 13 0M12 17v4m-4 0h8"),
    STORAGE("Armazenamento e privacidade", "M5 5h14l2 10v5H3v-5zM3 15h18m-5 2.5h2"),
}

private val OrionPalette.title: String get() = when (this) {
    OrionPalette.GRAPHITE -> "Grafite"; OrionPalette.BLACK -> "Preto"; OrionPalette.BLUE -> "Azul"
    OrionPalette.ROSE -> "Rosa"; OrionPalette.GREEN -> "Verde"; OrionPalette.VIOLET -> "Violeta"
    OrionPalette.AMBER -> "Âmbar"; OrionPalette.TURQUOISE -> "Turquesa"; OrionPalette.CORAL -> "Coral"
}
private val OrionDisplayMode.title: String get() = when (this) {
    OrionDisplayMode.DARK -> "Escuro"; OrionDisplayMode.LIGHT -> "Claro"; OrionDisplayMode.SYSTEM -> "Sistema"
}
private val OrionMaterial.title: String get() = if (this == OrionMaterial.FILMS) "Películas" else "Nuvens"

@Composable
fun SettingsScreen(
    report: OrionHealthReport,
    sentinelEnabled: Boolean? = null,
    onOpenVoice: () -> Unit = {},
    assistantRole: OrionAssistantRoleState = OrionAssistantRoleState.UNAVAILABLE,
    onConfigureAssistant: () -> Boolean = { false },
    personalizationEnabled: Boolean? = null,
    onSetPersonalizationEnabled: suspend (Boolean) -> Boolean = { false },
    onSetSentinelEnabled: suspend (Boolean) -> Boolean = { false },
    appearance: OrionAppearance? = null,
    onSetAppearance: suspend ((OrionAppearance) -> OrionAppearance) -> Boolean = { false },
    onBack: () -> Unit = {},
    onOpenMemories: () -> Unit = {},
    onOpenArchive: () -> Unit = {},
    presencePreview: @Composable () -> Unit = {},
    ambientControls: @Composable () -> Unit = {},
) {
    var section by rememberSaveable { mutableStateOf(Section.INDEX) }
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun open(next: Section) { error = null; section = next }
    fun back() { if (section == Section.INDEX) onBack() else open(Section.INDEX) }
    fun update(failure: String, operation: suspend () -> Boolean) {
        if (updating) return
        updating = true
        error = null
        scope.launch {
            try { if (!operation()) error = failure } finally { updating = false }
        }
    }
    BackHandler(enabled = section != Section.INDEX) { back() }
    rememberSaveableStateHolder().SaveableStateProvider(section.name) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewHeight = maxHeight
            val short = viewHeight < 650.dp
            val themePage = section == Section.THEMES
            val titleSize = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * .065f).coerceIn(30f, 38f)
            Column(Modifier.fillMaxSize()) {
                SettingsBackBar(themePage, ::back)
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
                    Spacer(Modifier.height(if (themePage && short) 16.dp else if (themePage) 22.dp else 24.dp))
                    val titleLine = titleSize * 1.13f
                    val titleModifier = if (section == Section.INDEX || themePage) Modifier.settingsLineBox(titleLine) else Modifier
                    Text(section.label, modifier = titleModifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge.copy(platformStyle = PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)),
                        fontSize = titleSize.sp, lineHeight = titleLine.sp, fontWeight = FontWeight(620),
                        letterSpacing = (-titleSize * .038f).sp)
                    Spacer(Modifier.height(if (themePage) 17.dp else 24.dp))
                    when (section) {
                        Section.INDEX -> {
                            for ((heading, items) in listOf("Preferências" to listOf(Section.THEMES, Section.MEMORY, Section.ALERTS),
                                "Dispositivo" to listOf(Section.VOICE, Section.PERMISSIONS, Section.STORAGE))) {
                                if (heading == "Dispositivo") Spacer(Modifier.height(24.dp))
                                GroupLabel(heading)
                                Panel(inset = true) {
                                    for ((i, entry) in items.withIndex()) {
                                        val subtitle = when (entry) {
                                            Section.THEMES -> appearance?.let { "${it.mode.title} · ${it.palette.title}" } ?: "Aparência e paleta"
                                            Section.MEMORY -> "Busca e memórias guardadas"
                                            Section.ALERTS -> "Sugestões de tarefas e horário silencioso"
                                            Section.PERMISSIONS -> "Microfone, avisos e alarmes"
                                            Section.VOICE -> "Fala, transcrições e assistente digital"
                                            Section.STORAGE -> "Arquivo local e backup"
                                            Section.INDEX -> ""
                                        }
                                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        SettingLink(entry.label, subtitle, entry.path) { open(entry) }
                                    }
                                }
                            }
                        }
                        Section.THEMES -> ThemeOptions(appearance ?: OrionAppearance(), appearance != null && !updating,
                            { change -> update("Não foi possível salvar o tema.") { onSetAppearance(change) } }, presencePreview,
                            if (short) 132.dp else (viewHeight * .23f).coerceIn(144.dp, 204.dp), if (short) 14.dp else 21.dp)
                        Section.MEMORY -> {
                            GroupLabel("Busca")
                            SettingSwitch("Personalização adaptativa", "Dê prioridade às memórias recentes e importantes quando houver vários resultados.",
                                personalizationEnabled, !updating) { selected ->
                                update("Não foi possível atualizar a personalização.") { onSetPersonalizationEnabled(selected) }
                            }
                            SpaceGroup("Memórias guardadas")
                            Panel { SettingLink("Ver memórias", "Abrir a aba Memórias no Arquivo", Section.MEMORY.path, onOpenMemories) }
                            SpaceGroup("No aplicativo Android")
                            Panel {
                                Disclosure("Privacidade de cada memória", "Ao criar ou corrigir uma memória, escolha se ela pode aparecer na busca e no contexto do chat.")
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Disclosure("Como a personalização funciona", "A importância e a recência ajudam a ordenar a busca. Seu retorno sobre as sugestões também ajuda a ajustar o horário dos avisos.")
                            }
                        }
                        Section.ALERTS -> {
                            GroupLabel("No Arquivo")
                            SettingSwitch("Sugestões de tarefas", "Receba sugestões sobre suas tarefas em aberto.",
                                sentinelEnabled, !updating) { selected ->
                                update("Não foi possível atualizar as sugestões.") { onSetSentinelEnabled(selected) }
                            }
                            SpaceGroup("No aplicativo Android")
                            Panel { Detail("Horário silencioso", "Das 22h às 8h, as sugestões ficam pausadas.") }
                            Spacer(Modifier.height(12.dp))
                            AndroidAccess(onlyNotifications = true)
                        }
                        Section.PERMISSIONS -> {
                            GroupLabel("Neste aparelho")
                            AndroidAccess(onlyNotifications = false)
                        }
                        Section.VOICE -> {
                            GroupLabel("Fala")
                            Panel { SettingLink("Abrir voz", "Reconhecimento local, conversas e histórico de transcrições.", Section.VOICE.path, onOpenVoice) }
                            SpaceGroup("No aplicativo Android")
                            Panel {
                                Detail("Assistente digital padrão", when (assistantRole) {
                                    OrionAssistantRoleState.UNAVAILABLE -> "Indisponível neste aparelho"
                                    OrionAssistantRoleState.NOT_SELECTED -> "O.R.I.O.N. não está selecionado"
                                    OrionAssistantRoleState.SELECTED_INACTIVE -> "Selecionado, aguardando o serviço do Android"
                                    OrionAssistantRoleState.ACTIVE -> "O.R.I.O.N. está ativo"
                                })
                                if (assistantRole != OrionAssistantRoleState.UNAVAILABLE) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    SettingLink("Configurar assistente no Android", "Abrir os aplicativos padrão do aparelho", Section.PERMISSIONS.path) {
                                        if (!onConfigureAssistant()) error = "Não foi possível abrir os apps padrão do Android."
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                            ambientControls()
                        }
                        Section.STORAGE -> {
                            GroupLabel("Neste aparelho")
                            Panel {
                                Detail("Arquivo local", "Os registros confirmados ficam guardados neste dispositivo.")
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SettingLink("Abrir Arquivo", "Ver e gerenciar os registros confirmados", Section.STORAGE.path, onOpenArchive)
                            }
                            SpaceGroup("No aplicativo Android")
                            Panel {
                                Detail("Armazenamento no aparelho", "O acesso aos registros depende do desbloqueio do usuário.")
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Detail("Backup do app: desativado", "Os registros ficam neste dispositivo.")
                                val config = report.subsystems[OrionSubsystem.CONFIGURATION]
                                if (config != OrionHealthStatus.HEALTHY) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Detail("Configurações locais", if (config == OrionHealthStatus.FAILED) "Falha na leitura" else "Aguardando disponibilidade")
                                }
                            }
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsBackBar(themePage: Boolean, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.CenterStart) {
        OutlinedButton(onClick = onBack, shape = MaterialTheme.shapes.small,
            modifier = Modifier.heightIn(min = 44.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface), contentPadding = PaddingValues(start = 10.dp, end = if (themePage) 13.dp else 14.dp)) {
            Glyph("m14 5-7 7 7 7", 17, MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(if (themePage) 6.dp else 5.dp))
            Text(if (themePage) "Configurações" else "Voltar", fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ThemeOptions(choice: OrionAppearance, enabled: Boolean, change: ((OrionAppearance) -> OrionAppearance) -> Unit,
    preview: @Composable () -> Unit, previewHeight: androidx.compose.ui.unit.Dp, gap: androidx.compose.ui.unit.Dp) {
    Panel { Box(modifier = Modifier.fillMaxWidth().height(previewHeight), contentAlignment = Alignment.Center) { preview() } }
    val dark = MaterialTheme.colorScheme.background.luminance() < .45f
    val applied = if (dark) OrionDisplayMode.DARK else OrionDisplayMode.LIGHT
    val material: @Composable () -> Unit = {
        OptionGroup("Animação", OrionMaterial.entries, choice.material, enabled, { it.title }) { next -> change { it.copy(material = next) } }
    }
    val appearance: @Composable () -> Unit = {
        OptionGroup("Aparência", listOf(OrionDisplayMode.LIGHT, OrionDisplayMode.DARK), applied, enabled, { it.title }) { mode ->
            change { it.copy(mode = mode) }
        }
    }
    Spacer(Modifier.height(gap))
    if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 480) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) { material() }
            Column(Modifier.weight(1f)) { appearance() }
        }
    } else {
        material()
        Spacer(Modifier.height(gap))
        appearance()
    }
    Spacer(Modifier.height(gap))
    Text("Paleta de cores", Modifier.settingsLineBox(17f), fontSize = 13.sp, fontWeight = FontWeight(540),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Panel {
        Column(Modifier.selectableGroup()) {
            for (palette in OrionPalette.entries) {
                val colors = palette.colors(dark)
                Row(
                    Modifier.fillMaxWidth().selectable(choice.palette == palette, enabled = enabled, role = Role.RadioButton) {
                        change { it.copy(palette = palette) }
                    }.heightIn(min = 49.dp).background(if (choice.palette == palette) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface).padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    Row(Modifier.size(46.dp, 22.dp).clip(MaterialTheme.shapes.extraSmall)
                        .border(1.dp, colors.mid, MaterialTheme.shapes.extraSmall)) {
                        for (color in listOf(colors.surface, colors.mid, colors.hot)) Spacer(Modifier.weight(1f).fillMaxHeight().background(color))
                    }
                    Text(palette.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Box(Modifier.size(17.dp).border(1.5.dp, if (palette == choice.palette) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
                        if (palette == choice.palette) Spacer(Modifier.size(7.dp).background(MaterialTheme.colorScheme.tertiary, CircleShape))
                    }
                }
                if (palette != OrionPalette.entries.last()) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
    Spacer(Modifier.height(gap))
    SettingSwitch("Seguir tema do sistema", "Acompanhar a aparência escolhida no Android.",
        choice.mode == OrionDisplayMode.SYSTEM, enabled) { follow ->
        change { it.copy(mode = if (follow) OrionDisplayMode.SYSTEM else applied) }
    }
}

@Composable
private fun <T> OptionGroup(title: String, values: List<T>, selected: T, enabled: Boolean, label: (T) -> String, select: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.settingsLineBox(17f), style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, fontWeight = FontWeight(540), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Panel(shape = RoundedCornerShape(10.dp)) {
            Row(Modifier.fillMaxWidth().selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (value in values) {
                    val shape = RoundedCornerShape(6.dp)
                    val chosen = value == selected
                    val highlight = if (chosen) Modifier.background(MaterialTheme.colorScheme.background, shape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, shape) else Modifier
                    Box(Modifier.weight(1f).clip(shape).then(highlight)
                        .selectable(chosen, enabled = enabled, role = Role.RadioButton) { select(value) }
                        .heightIn(min = 44.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                        Text(label(value), style = MaterialTheme.typography.labelLarge, fontSize = 14.sp, fontWeight = FontWeight(550),
                            color = if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingLink(title: String, detail: String, path: String, action: () -> Unit) {
    val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp <= 375
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action).heightIn(min = 55.dp)
        .padding(horizontal = if (narrow) 12.dp else 15.dp, vertical = if (narrow) 12.dp else 13.dp),
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 9.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (narrow) 25.dp else 24.dp, 32.dp), contentAlignment = Alignment.Center) {
            Glyph(path, 19, MaterialTheme.colorScheme.tertiary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp,
                lineHeight = 20.25.sp, letterSpacing = (-.18).sp, fontWeight = FontWeight(550))
            Caption(detail)
        }
        Glyph("m9 5 7 7-7 7", 16)
    }
}

@Composable
private fun SpaceGroup(title: String) {
    Spacer(Modifier.height(24.dp))
    GroupLabel(title)
}

@Composable
private fun Disclosure(title: String, body: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.heightIn(min = 55.dp)
        .padding(horizontal = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight(550))
        Glyph(if (expanded) "m5 9 7 7 7-7" else "m9 5 7 7-7 7", 16)
    }
    if (expanded) Box(Modifier.padding(start = 15.dp, end = 15.dp, bottom = 14.dp)) { Caption(body) }
}

@Composable
private fun SettingSwitch(title: String, detail: String, checked: Boolean?, enabled: Boolean, update: (Boolean) -> Unit) {
    Panel {
        Row(Modifier.fillMaxWidth().toggleable(checked == true, enabled = enabled && checked != null, role = Role.Switch,
            onValueChange = update).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Caption(detail)
            }
            Switch(checked = checked == true, enabled = enabled && checked != null, onCheckedChange = null)
        }
    }
}

@Composable
private fun AndroidAccess(onlyNotifications: Boolean) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        revision++
        onPauseOrDispose { }
    }
    fun launch(intent: Intent) {
        failed = false
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { failed = true } catch (_: SecurityException) { failed = true }
    }
    val notifications = remember(revision, context) { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    val uri = Uri.fromParts("package", context.packageName, null)
    Panel {
        if (!onlyNotifications) {
            val granted = remember(revision, context) { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
            Detail("Microfone", if (granted) "Permitido" else "Não autorizado")
            HorizontalDivider()
        }
        Detail("Notificações do Android", if (notifications) "Ativadas" else "Desativadas")
        if (!onlyNotifications) {
            val exact = remember(revision, context) { context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }
            HorizontalDivider()
            Detail("Alarmes exatos", if (exact) "Permitidos" else "Acesso especial desativado")
        }
    }
    OutlinedButton(onClick = {
        launch(if (onlyNotifications) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
    }, shape = MaterialTheme.shapes.small) { Text(if (onlyNotifications) "Configurar notificações no Android" else "Gerenciar permissões no Android") }
    if (!onlyNotifications) OutlinedButton(onClick = { launch(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)) },
        shape = MaterialTheme.shapes.small) { Text("Acesso a alarmes exatos") }
    if (failed) Text("Não foi possível abrir as configurações do Android.", color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Panel(shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.medium, inset: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = shape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(if (inset) 1.dp else 0.dp), content = content) }
}

@Composable
private fun Detail(title: String, text: String) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Caption(text)
    }
}

/** Preserve the CSS line box for a single label; large accessibility fonts can grow. */
@Composable
private fun Modifier.settingsLineBox(height: Float): Modifier {
    val density = LocalDensity.current
    if (density.fontScale > 1.3f) return this
    return this.height(with(density) { height.sp.toDp() }).wrapContentHeight(Alignment.CenterVertically, unbounded = true)
}

@Composable
private fun GroupLabel(title: String) {
    Text(title, Modifier.padding(start = 2.dp, bottom = 9.dp).settingsLineBox(17f),
        fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = .13.sp,
        fontWeight = FontWeight(580), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, lineHeight = 18.85.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Glyph(path: String, size: Int, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val vector = remember(path) {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            addPath(PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.65f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }
    Icon(vector, contentDescription = null, modifier = Modifier.size(size.dp), tint = color)
}

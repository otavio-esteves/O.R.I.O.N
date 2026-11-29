package network.orion.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

private val eventTimeFormat = DateTimeFormatterBuilder()
    .appendPattern("dd/MM/uuuu · HH:mm:ss")
    .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
    .appendPattern(" XXX")
    .toFormatter(Locale.forLanguageTag("pt-BR"))

fun formatOrionEventTime(at: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    eventTimeFormat.format(at.atZone(zone))

@Composable
fun OrionPageHeading(title: String, description: String? = null) {
    val size = (LocalConfiguration.current.screenWidthDp * .065f).coerceIn(30f, 38f)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, style = OrionTextStyle(size, 620, size * 1.13f, -size * .038f))
        if (description != null) Text(description, style = OrionTextStyle(15f, 450, 22f),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun OrionSectionLabel(text: String) {
    Text(text, Modifier.semantics { heading() }, style = OrionTextStyle(14f, 550, 20f),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun OrionPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = colors.surface, contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
fun OrionInfoRow(label: String, value: String, modifier: Modifier = Modifier) {
    val row = modifier.fillMaxWidth().clearAndSetSemantics { text = AnnotatedString("$label: $value") }
    val labelStyle = OrionTextStyle(14f, 450, 20f).copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val valueStyle = OrionTextStyle(15f, 550, 21f)
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(row, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = labelStyle)
            Text(value, style = valueStyle)
        }
    } else {
        FlowRow(row, horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, Modifier.padding(end = 12.dp), style = labelStyle)
            Text(value, style = valueStyle)
        }
    }
}

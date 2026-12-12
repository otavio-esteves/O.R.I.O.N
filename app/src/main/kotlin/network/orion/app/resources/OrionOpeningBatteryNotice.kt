package network.orion.app.resources

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.delay

internal class OrionOpeningBatteryNotice : ViewModel() {
    private var opening = 0L
    private var foreground = false
    var visibleOpening by mutableStateOf<Long?>(null)
        private set

    fun open() {
        if (!foreground) {
            foreground = true
            visibleOpening = ++opening
        }
    }
    fun dismiss(id: Long) { if (visibleOpening == id) visibleOpening = null }
    fun leave() { foreground = false; visibleOpening = null }
}

@Composable
internal fun OpeningBatteryNotice(notice: OrionOpeningBatteryNotice) {
    val opening = notice.visibleOpening ?: return
    val duration = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = 4_000, containsText = true,
    ) ?: 4_000L
    LaunchedEffect(opening, duration) {
        delay(duration)
        notice.dismiss(opening)
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            "Usar o O.R.I.O.N. pode fazer a bateria acabar mais rápido.",
            modifier = Modifier.widthIn(max = 420.dp)
                .background(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.shapes.medium)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.inverseOnSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

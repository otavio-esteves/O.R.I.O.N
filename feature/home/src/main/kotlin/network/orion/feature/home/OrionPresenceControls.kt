package network.orion.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun OrionTextStyle(
    size: Float,
    weight: Int,
    line: Float,
    spacing: Float = 0f,
    mono: Boolean = false,
): TextStyle {
    val family =
        if (mono) MaterialTheme.typography.labelSmall.fontFamily
        else MaterialTheme.typography.bodyMedium.fontFamily
    return TextStyle(
        color = MaterialTheme.colorScheme.onSurface,
        fontFamily = family,
        fontWeight = FontWeight(weight),
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = spacing.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle =
            LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
}

/** A CSS line box centers the font metrics inside its specified line height. */
@Composable
fun Modifier.orionLineBox(lineHeight: Float): Modifier {
    val density = LocalDensity.current
    if (density.fontScale > 1.3f) return this
    return height(with(density) { lineHeight.sp.toDp() })
        .wrapContentHeight(Alignment.CenterVertically, unbounded = true)
}

enum class OrionGlyph(val resource: Int) {
    BACK(R.drawable.orion_back),
    CLOSE(R.drawable.orion_close),
    LIBRARY(R.drawable.orion_archive),
    SETTINGS(R.drawable.orion_settings),
    MIC(R.drawable.orion_voice),
    PEN(R.drawable.orion_write),
    ARROW(R.drawable.orion_arrow),
    SEND(R.drawable.orion_send),
    STOP(R.drawable.orion_stop),
    CLOCK(R.drawable.orion_reminders),
    CHECK(R.drawable.orion_proto_check),
    PLAY(R.drawable.orion_play),
}

@Composable
fun OrionGlyphIcon(glyph: OrionGlyph, size: Dp, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Icon(painterResource(glyph.resource), null, Modifier.size(size), tint)
}

@Composable
fun OrionPrototypeButton(
    label: String,
    onClick: () -> Unit,
    glyph: OrionGlyph,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    action: Boolean = false,
    iconOnly: Boolean = false,
    bare: Boolean = false,
    enabled: Boolean = true,
    compactInsets: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    val fg =
        when {
            !enabled && iconOnly -> c.onSurface
            !enabled -> c.onSurfaceVariant
            primary -> c.background
            bare -> c.onSurfaceVariant
            else -> c.onSurface
        }
    val bg =
        when {
            !enabled -> c.surfaceContainerHigh
            primary -> c.primary
            bare -> Color.Transparent
            else -> c.surface
        }
    val desc = if (iconOnly) Modifier.semantics { contentDescription = label } else Modifier
    val border = if (bare || primary) Modifier else Modifier.border(1.dp, c.outline, shape)
    Row(
        modifier
            .then(if (iconOnly) Modifier.width(44.dp) else Modifier)
            .heightIn(min = if (action) 48.dp else 44.dp)
            .clip(shape)
            .background(bg)
            .then(border)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(desc)
            .padding(
                start = when { iconOnly -> 0.dp; compactInsets -> 6.dp; glyph == OrionGlyph.BACK -> 10.dp; !action && !primary -> 15.dp; else -> 14.dp },
                end = when { iconOnly -> 0.dp; compactInsets -> 6.dp; glyph == OrionGlyph.BACK -> 13.dp; !action && !primary -> 15.dp; else -> 14.dp },
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OrionGlyphIcon(glyph, if (iconOnly || action) 19.dp else 17.dp, fg)
        if (!iconOnly) {
            Spacer(Modifier.width(if (compactInsets) 5.dp else if (action) 8.dp else if (glyph == OrionGlyph.BACK) 6.dp else 7.dp))
            Text(
                label,
                style =
                    OrionTextStyle(
                        if (action) 15f else 14f,
                        if (action) 520 else 500,
                        if (action) 19.5f else 17f,
                    ),
                color = fg,
            )
        }
    }
}

@Composable
fun Modifier.orionPresenceBackground(): Modifier {
    val c = MaterialTheme.colorScheme
    return background(c.background).drawWithCache {
        val origin = Offset(size.width * .48f, size.height * .33f)
        // CSS farthest-corner ellipse, with its last color stop at 56%.
        val rx = size.width * .52f * 1.41421356f * .56f
        val ry = size.height * .67f * 1.41421356f * .56f
        val brush =
            Brush.radialGradient(
                listOf(c.surface, c.surface.copy(alpha = 0f)),
                origin,
                rx.coerceAtLeast(1f),
            )
        onDrawBehind {
            if (c.background != Color.Black && rx > 0f && ry > 0f)
                scale(1f, ry / rx, origin) { drawCircle(brush, rx, origin) }
        }
    }
}

@Composable
fun OrionStatus(state: String, active: Boolean) {
    val c = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(4) { index ->
                val h =
                    if (!active) 2.dp
                    else
                        when (index) {
                            1 -> 8.dp
                            2 -> 5.dp
                            else -> 2.dp
                        }
                Spacer(
                    Modifier.size(2.dp, h)
                        .background(
                            if (active) c.tertiary else c.onSurfaceVariant,
                            RoundedCornerShape(3.dp),
                        )
                )
            }
        }
        Text(
            state,
            modifier = Modifier.orionLineBox(16.5f),
            color = c.onSurfaceVariant,
            style = OrionTextStyle(11f, 450, 16.5f, .165f, mono = true),
        )
    }
}

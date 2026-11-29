package network.orion.feature.home

import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

data class OrionPresenceInk(val core: Color, val hot: Color, val mid: Color, val dim: Color, val light: Boolean, val cloudPalette: String = "GRAPHITE")
enum class OrionPresenceMaterial { FILMS, CLOUDS }
val LocalOrionPresenceInk = staticCompositionLocalOf<OrionPresenceInk?> { null }
val LocalOrionPresenceMaterial = staticCompositionLocalOf { OrionPresenceMaterial.FILMS }

private fun stageScale(width: Float, height: Float, density: Float, material: OrionPresenceMaterial): Float =
    if (material == OrionPresenceMaterial.CLOUDS) minOf(width / 360f, height / 294f, 1.4f * density)
    else minOf(width / 320f, height / 290f, 1.48f * density)

/** The surface observes an interaction. It never requests the microphone or executes a command. */
@Composable
fun OrionPresence(
    modifier: Modifier = Modifier,
    posture: OrionPresencePosture = OrionPresencePosture.IDLE,
    volume: Float = 0f,
    editRevision: Int = 0,
    paused: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val ink = LocalOrionPresenceInk.current ?: OrionPresenceInk(
        scheme.onBackground, lerp(scheme.primary, scheme.onBackground, .55f), scheme.primary,
        lerp(scheme.primary, scheme.background, .6f), scheme.background.luminance() > .5f,
    )
    val material = LocalOrionPresenceMaterial.current
    val motion = remember { OrionFilmMotion(posture) }
    val layered = material == OrionPresenceMaterial.FILMS && LocalView.current.isHardwareAccelerated && !LocalInspectionMode.current
    val painter = remember(ink,material,layered) {
        if (layered) null else if (material == OrionPresenceMaterial.CLOUDS) orionCloudPainter(ink) else OrionFilmPainter(ink)
    }
    var surface by remember { mutableStateOf<OrionFilmSurface?>(null) }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    val deviceDensity = LocalDensity.current
    val fit = stageScale(bounds.width.toFloat(),bounds.height.toFloat(),deviceDensity.density,material)
    val amplitude by rememberUpdatedState(volume)
    var paintTick by remember { mutableIntStateOf(0) }
    var motionAllowed by remember { mutableStateOf(false) }
    var previousEdit by remember { mutableIntStateOf(editRevision) }
    var visible by remember { mutableStateOf(true) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = visible && !paused && lifecycle.isAtLeast(Lifecycle.State.STARTED) && LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(editRevision) {
        if (previousEdit != editRevision && active && motionAllowed) motion.edit()
        previousEdit = editRevision
    }
    LaunchedEffect(active, posture, material, surface, fit, ink) {
        fun present() {
            if (layered) surface?.offer(motion,ink,fit) else paintTick++
        }
        if (!active) motion.release()
        val systemMotion = coroutineContext[MotionDurationScale]
        // Compose initializes its system scale observer on the first read, which writes state.
        systemMotion?.scaleFactor
        snapshotFlow { systemMotion?.scaleFactor ?: 1f }.collectLatest { scale ->
            motionAllowed = scale > 0f
            if (!motionAllowed) {
                motion.advance(0f, posture, 0f, still = true)
                present()
                return@collectLatest
            }
            present()
            if (!active) return@collectLatest
            var previous = withInfiniteAnimationFrameNanos { it }
            while (true) {
                val interval = if (material == OrionPresenceMaterial.FILMS) 32_000_000L
                    else if (posture == OrionPresencePosture.LISTENING || motion.interacting) 31_000_000L else 49_000_000L
                // Most display ticks have no new film frame on a 90/120 Hz panel.
                // Sleep for the quiet part and still present on a native vsync.
                delay(interval / 1_000_000L - 8L)
                var now = withInfiniteAnimationFrameNanos { it }
                while (now - previous < interval) now = withInfiniteAnimationFrameNanos { it }
                motion.advance((now - previous).coerceAtMost(90_000_000L) / (scale * 1_000_000_000f), posture, amplitude)
                previous = now
                present()
            }
        }
    }
    Box(modifier.onSizeChanged { bounds = it }.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        .pointerInput(motion, active, motionAllowed, material) {
            if (!active || !motionAllowed) return@pointerInput
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val radius = stageScale(size.width.toFloat(), size.height.toFloat(), density, material) *
                        (if (material == OrionPresenceMaterial.CLOUDS) 128f else OrionFilmMesh.RADIUS)
                    if (radius <= 0f) return@awaitEachGesture
                    val x = (down.position.x - size.width*.5f)/radius
                    val y = (down.position.y - size.height*.5f)/radius
                    val cloud = material == OrionPresenceMaterial.CLOUDS
                    if (!cloud && x*x+y*y > 1.035f*1.035f) return@awaitEachGesture
                    motion.contact(x,y,cloud)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!finger.pressed || finger.isConsumed) break
                        motion.contact((finger.position.x-size.width*.5f)/radius, (finger.position.y-size.height*.5f)/radius, cloud)
                    } while (true)
                    motion.release()
                }
            } finally {
                motion.release()
            }
        }) {
        if (layered) {
            if (fit > 0f) {
                AndroidView(
                    factory = { context -> OrionFilmSurface(context).also { surface = it } },
                    modifier = Modifier.align(Alignment.Center).size(with(deviceDensity) { (260f*fit).toDp() }),
                    onReset = null,
                    onRelease = {
                        it.close()
                        if (surface === it) surface = null
                    },
                    update = {},
                )
            }
        } else {
            Canvas(Modifier.fillMaxSize().graphicsLayer()) {
                // Observe at draw time so the Canvas fallback invalidates only its own layer.
                @Suppress("UNUSED_VARIABLE") val frame = paintTick
                if (fit > 0f) drawIntoCanvas {
                    val canvas = it.nativeCanvas
                    val save = canvas.save()
                    canvas.translate(size.width*.5f, size.height*.5f)
                    val scale = if (material == OrionPresenceMaterial.CLOUDS) fit else motion.breathingScale * fit
                    canvas.scale(scale,scale)
                    painter?.draw(canvas, motion, scale)
                    canvas.restoreToCount(save)
                }
            }
        }
    }
}

internal interface OrionPresencePainter { fun draw(canvas: AndroidCanvas, motion: OrionFilmMotion, pixelsPerUnit: Float) }

private fun Color.tone(alpha: Float) = copy(alpha = alpha).toArgb()

internal class OrionFilmPainter(private val ink: OrionPresenceInk) : OrionPresencePainter {
    private val mesh = OrionFilmMesh()
    private val path = Path()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val radius = OrionFilmMesh.RADIUS
    private val ring = LinearGradient(-radius, -radius*.58f, radius, radius*.58f,
        intArrayOf(ink.hot.tone(.48f), ink.mid.tone(.23f), ink.dim.tone(.4f), ink.hot.tone(.54f)),
        floatArrayOf(0f,.42f,.78f,1f), Shader.TileMode.CLAMP)
    private val skins = Array(3) { arrayOfNulls<LinearGradient>(256) }
    private fun skin(sheet: Int): LinearGradient {
        val key = (mesh.glint*255f+.5f).toInt().coerceIn(0,255)
        skins[sheet][key]?.let { return it }
        val strength = mesh.strength(sheet)
        val center = key/255f
        return LinearGradient(-radius,28f,radius,-28f,
            intArrayOf(ink.dim.tone(.055f), ink.mid.tone(.12f*strength),
                ink.hot.tone((if (ink.light) .24f else .29f)*strength), ink.mid.tone(.12f*strength), ink.dim.tone(.055f)),
            floatArrayOf(0f,center-.19f,center,center+.16f,1f),Shader.TileMode.CLAMP
        ).also { skins[sheet][key] = it }
    }
    private val strokes = OrionFilmStrokes(ink.mid.toArgb(), ink.core.toArgb(), ink.hot.toArgb())
    private val gleam = LinearGradient(0f,0f,1f,0f, intArrayOf(ink.core.tone(0f),ink.core.toArgb(),ink.core.tone(0f)),
        floatArrayOf(0f,.54f,1f),Shader.TileMode.CLAMP)
    private val matrix = Matrix()
    private val transform = floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f)
    private val brightStrands = intArrayOf(1,3,6)

    override fun draw(canvas: AndroidCanvas, motion: OrionFilmMotion, pixelsPerUnit: Float) {
        pen.shader = ring
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = .82f
        pen.alpha = 255
        canvas.drawCircle(0f,0f,radius,pen)
        for (i in 0..2) {
            mesh.project(i,motion)
            pen.shader = skin(i)
            pen.alpha = 255
            pen.style = Paint.Style.FILL
            val last = OrionFilmMesh.COLUMNS-1
            val back = mesh.strands.last()
            trace(mesh.strands.first(),0,last)
            for (r in 1 until OrionFilmMesh.ROWS) path.lineTo(mesh.strands[r][2*last],mesh.strands[r][2*last+1])
            for (c in last-1 downTo 0) path.lineTo(back[2*c],back[2*c+1])
            for (r in OrionFilmMesh.ROWS-2 downTo 1) path.lineTo(mesh.strands[r][0],mesh.strands[r][1])
            path.close()
            canvas.drawPath(path,pen)
            strokes.prepare(mesh, pixelsPerUnit)
            pen.shader = null
            pen.color = android.graphics.Color.WHITE
            canvas.drawVertices(AndroidCanvas.VertexMode.TRIANGLE_STRIP, strokes.vertices.size,
                strokes.vertices, 0, null, 0, strokes.colors, 0, strokes.indices, 0, strokes.indices.size, pen)
        }
        val first = (mesh.gleamCenter-8).coerceAtLeast(0)
        val last = (mesh.gleamCenter+8).coerceAtMost(OrionFilmMesh.COLUMNS-1)
        val spine = mesh.strands[3]
        val dx = spine[2*last]-spine[2*first]
        val dy = spine[2*last+1]-spine[2*first+1]
        transform[0] = dx; transform[1] = -dy; transform[2] = spine[2*first]
        transform[3] = dy; transform[4] = dx; transform[5] = spine[2*first+1]
        matrix.setValues(transform)
        gleam.setLocalMatrix(matrix)
        pen.style = Paint.Style.STROKE
        pen.shader = gleam
        pen.strokeWidth = .77f
        pen.alpha = (255*mesh.gleamIntensity).roundToInt()
        for (r in brightStrands) {
            trace(mesh.strands[r],first,last)
            canvas.drawPath(path,pen)
        }
    }

    private fun trace(points: FloatArray, first: Int, last: Int) {
        path.rewind()
        path.moveTo(points[2*first],points[2*first+1])
        for (c in first+1..last) path.lineTo(points[2*c],points[2*c+1])
    }
}

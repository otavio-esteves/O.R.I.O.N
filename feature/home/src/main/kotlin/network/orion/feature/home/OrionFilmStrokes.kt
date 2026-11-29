package network.orion.feature.home

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One indexed strip for all the filaments in a sheet. A solid core and two
 * coverage fringes approximate an antialiased stroke in physical pixel space.
 * Degenerate triangles join the independent strips without painting across gaps.
 */
internal class OrionFilmStrokes(mid: Int, core: Int, hot: Int) {
    private val columns = OrionFilmMesh.COLUMNS
    private val rows = OrionFilmMesh.ROWS
    private val stops = floatArrayOf(0f, .26f, .46f, .63f, 1f)
    private val pigment = intArrayOf(mid, mid, core, hot, mid)
    private val opacity = floatArrayOf(.35f,.81f,.98f,.88f,.39f)
    private val ramp = IntArray(256)
    val vertices = FloatArray(rows * columns * 4 * 2)
    val colors = IntArray(rows * columns * 4)
    val indices = ShortArray(rows * 3 * (columns * 2 + 2) - 2)

    init {
        var n = 0
        for (r in 0 until rows) for (band in 0 until 3) {
            val start = r * columns * 4 + band
            if (n > 0) {
                indices[n] = indices[n - 1]
                indices[n + 1] = start.toShort()
                n += 2
            }
            for (c in 0 until columns) {
                indices[n++] = (start + c * 4).toShort()
                indices[n++] = (start + c * 4 + 1).toShort()
            }
        }
    }

    private fun rebuildRamp(glint: Float) {
        stops[1] = glint - .20f
        stops[2] = glint
        stops[3] = glint + .17f
        var segment = 0
        for (i in ramp.indices) {
            val t = i / 255f
            while (segment < 3 && t > stops[segment+1]) segment++
            val weight = (t-stops[segment]) / (stops[segment+1]-stops[segment])
            val a = pigment[segment]
            val b = pigment[segment+1]
            fun channel(shift: Int): Int {
                val lo = (a ushr shift) and 255
                val hi = (b ushr shift) and 255
                return (lo + (hi-lo)*weight).roundToInt()
            }
            val alpha = (255 * (opacity[segment] + (opacity[segment+1] - opacity[segment])*weight)).roundToInt()
            ramp[i] = (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }

    fun prepare(mesh: OrionFilmMesh, pixelsPerUnit: Float) {
        rebuildRamp(mesh.glint)
        val halfPixel = .5f / pixelsPerUnit
        // The approved canvas gradient runs from (-122,12) to (122,-20).
        val gradientX = 244f * 255f / (244f * 244f + 32f * 32f)
        val gradientY = -32f * 255f / (244f * 244f + 32f * 32f)
        var vertex = 0
        for (row in 0 until rows) {
            val curve = mesh.strands[row]
            val halfWidth = if (row == 0 || row == rows-1) .445f else .32f
            val outer = halfWidth + halfPixel
            val inner = abs(halfWidth - halfPixel)
            val strength = mesh.ink[row] * minOf(1f, halfWidth / halfPixel)
            for (c in 0 until columns) {
                val prev = 2 * maxOf(0, c-1)
                val next = 2 * minOf(columns-1, c+1)
                val dx = curve[next] - curve[prev]
                val dy = curve[next+1] - curve[prev+1]
                val inverseLength = 1f / sqrt(dx*dx + dy*dy).coerceAtLeast(.0001f)
                val nx = -dy * inverseLength
                val ny = dx * inverseLength
                val x = curve[2*c]
                val y = curve[2*c+1]
                val color = ramp[((x+122f)*gradientX + (y-12f)*gradientY).roundToInt().coerceIn(0,255)]
                val rgb = color and 0x00ffffff
                val center = (((color ushr 24)*strength).roundToInt() shl 24) or rgb
                val o = 2*vertex
                vertices[o] = x - nx*outer; vertices[o+1] = y - ny*outer
                vertices[o+2] = x - nx*inner; vertices[o+3] = y - ny*inner
                vertices[o+4] = x + nx*inner; vertices[o+5] = y + ny*inner
                vertices[o+6] = x + nx*outer; vertices[o+7] = y + ny*outer
                colors[vertex] = rgb; colors[vertex+1] = center
                colors[vertex+2] = center; colors[vertex+3] = rgb
                vertex += 4
            }
        }
    }
}

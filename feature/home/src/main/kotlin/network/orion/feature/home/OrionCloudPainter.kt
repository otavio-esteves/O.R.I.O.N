package network.orion.feature.home

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Tileable value noise is baked once. Each frame bends it along a moving cloud front. */
internal class OrionCloudPainter(ink: OrionPresenceInk) : OrionPresencePainter {
    private val side = 128
    private val bitmap = Bitmap.createBitmap(side,side, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(side*side)
    private val axis = FloatArray(side) { (it+.5f)*2f/side-1f }
    private val depth = FloatArray(side*side) { index ->
        val x = axis[index%side]
        val y = axis[index/side]
        sqrt((1f-x*x-y*y).coerceAtLeast(0f))
    }
    private val horizon = FloatArray(side)
    private val tones = cloudTones(ink.cloudPalette)
    private val ramp = IntArray(256) {
        val f = it * (if (ink.light) .97f else 1f) * 3 / 255
        val k = f.toInt().coerceAtMost(2)
        val weight = f-k
        fun channel(shift: Int): Int {
            val low = (tones[k] ushr shift) and 255
            val high = (tones[k+1] ushr shift) and 255
            return (low + (high-low)*weight).roundToInt() shl shift
        }
        (255 shl 24) or channel(16) or channel(8) or channel(0)
    }
    private val bounds = RectF(-128f,-128f,128f,128f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    override fun draw(canvas: Canvas, motion: OrionFilmMotion, pixelsPerUnit: Float) {
        val travel = motion.stageTime*.77f
        val drift = travel*7.2f
        val panX = motion.stagePanX
        val panY = motion.stagePanY
        val lean = -.36f*cos(.55f*travel)-.22f*sin(.83f*travel)+.24f*panX
        val tide = .14f+.16f*sin(.61f*travel)-.16f*sin(.93f*travel)+.20f*panY+.18f*motion.level
        val bloom = .13f*motion.attention+.14f*motion.level
        val wind = .26f*sin(.52f*travel)+.14f*panX
        for (x in axis.indices) {
            val u = axis[x]
            horizon[x] = tide+lean*u+.15f*sin(2.6f*u-.64f*travel)+.09f*cos(4f*u+.53f*travel)
        }
        for (i in pixels.indices) {
            val z = depth[i]
            if (z<=0f) continue
            val x = i%side
            val px = axis[x]*(1.12f-.12f*z)-.24f*panX*z
            val py = axis[i/side]+.12f*(1-z)-.12f*panY*z
            val slow = noise(31*px+26+drift,35*py+61-drift*.42f)-.5f
            val roll = noise(65*px+slow*61+drift*.76f,55*(py+px*wind)-slow*42-drift*.53f)-.5f
            val fray = noise(113*px+roll*41-drift*.46f+52,126*py+36*slow+27+drift*.28f)-.5f
            val slope = horizon[x]-py
            val back = ease(.58f+slope+.63f*slow+.24f*roll+.08f*z)
            val sky = .08f+.15f*(.64f-.3f*px-.42f*py).coerceIn(0f,1f)+.043f*z+.13f*slow+.085f*roll
            val clear = sky+(.785f+.078f*z-sky)*back
            val lace = noise(150*(px-.43f*py)+58*roll+17+drift*.5f,82*py-89*slow+29*fray)-.5f
            val leading = ease(.60f+2.55f*(slope+1.23f*slow+.93f*roll+.38f*fray+.175f*lace+bloom))
            val thinning = 1-ease(1.66f*(slope+.54f*slow+.30f*roll-.20f))
            val pocket = ease(.35f+2.25f*roll-1.30f*slow+.80f*fray)
            val sun = (.88f+.10f*z+.14f*slow-.06f*px-.19f*pocket).coerceIn(0f,1f)
            val tone = clear+(1-clear)*leading*thinning*sun+.068f*slow+.044f*roll+
                4*leading*(1-leading)*(.091f*fray+.05f*lace)
            pixels[i] = ramp[(tone.coerceIn(0f,1f)*255).roundToInt()]
        }
        bitmap.setPixels(pixels,0,side,0,0,side,side)
        canvas.drawBitmap(bitmap,null,bounds,paint)
    }

    companion object {
        private const val PERIOD = 128
        private const val MASK = PERIOD-1
        fun ease(input: Float): Float {
            val t = input.coerceIn(0f,1f)
            return t*t*(3-2*t)
        }

        val grain = FloatArray(PERIOD*PERIOD).apply {
            var seed = 7331
            for ((cells,weight) in arrayOf(4 to .55f,8 to .27f,16 to .13f,32 to .05f)) {
                val grid = FloatArray(cells*cells) {
                    seed = seed*1664525+1013904223
                    seed.toUInt().toFloat()/4294967296f
                }
                for (y in 0 until PERIOD) for (x in 0 until PERIOD) {
                    val gx = x*cells.toFloat()/PERIOD
                    val gy = y*cells.toFloat()/PERIOD
                    val ix = gx.toInt()
                    val iy = gy.toInt()
                    val fx = ease(gx-ix)
                    val fy = ease(gy-iy)
                    val jx = (ix+1)%cells
                    val jy = (iy+1)%cells
                    val a = grid[iy*cells+ix]*(1-fx)+grid[iy*cells+jx]*fx
                    val b = grid[jy*cells+ix]*(1-fx)+grid[jy*cells+jx]*fx
                    this[y*PERIOD+x] += weight*(a*(1-fy)+b*fy)
                }
            }
        }
        fun noise(x: Float,y: Float): Float {
            val ix = floor(x).toInt()
            val iy = floor(y).toInt()
            val fx = x-ix
            val fy = y-iy
            val row = (iy and MASK)*PERIOD
            val next = ((iy+1) and MASK)*PERIOD
            val l = ix and MASK
            val r = (ix+1) and MASK
            return (grain[row+l]*(1-fx)+grain[row+r]*fx)*(1-fy)+(grain[next+l]*(1-fx)+grain[next+r]*fx)*fy
        }
    }
}


internal fun orionCloudPainter(ink: OrionPresenceInk): OrionPresencePainter =
    if (Build.VERSION.SDK_INT >= 33) OrionShaderClouds(ink) else OrionCloudPainter(ink)

private fun cloudTones(palette: String): IntArray = when (palette) {
    "BLACK" -> intArrayOf(0x202020, 0x676767, 0xbdbdbd, 0xf4f4f4)
    "BLUE" -> intArrayOf(0x125ac5, 0x268eea, 0xa0dff8, 0xfffbed)
    "ROSE" -> intArrayOf(0x81324f, 0xcf739d, 0xf1c6d7, 0xfff4ef)
    "GREEN" -> intArrayOf(0x185543, 0x449d7c, 0xb2e1c9, 0xf4f8e9)
    "VIOLET" -> intArrayOf(0x533e86, 0x9777c5, 0xd3c6ec, 0xfaf4fa)
    "AMBER" -> intArrayOf(0x7c461f, 0xc88c42, 0xeed1a0, 0xfff7e6)
    "TURQUOISE" -> intArrayOf(0x135d68, 0x35a6ae, 0xade2df, 0xf0f9f0)
    "CORAL" -> intArrayOf(0x914937, 0xde886a, 0xf3cbb1, 0xfff4e8)
    else -> intArrayOf(0x263a40, 0x608388, 0xb0ccc8, 0xf4f2e5)
}

/** Hardware canvas samples a stationary, tileable texture. Only scalar uniforms change each frame. */
@RequiresApi(33)
private class OrionShaderClouds(ink: OrionPresenceInk) : OrionPresencePainter {
    private val program = RuntimeShader(CLOUD_SHADER).apply {
        val grain = OrionCloudPainter.grain
        val pixels = IntArray(grain.size) { 0xff000000.toInt() or ((grain[it]*255).roundToInt()*0x010101) }
        val texture = Bitmap.createBitmap(pixels, 128, 128, Bitmap.Config.ARGB_8888)
        val sampler = BitmapShader(texture, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        sampler.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        setInputBuffer("grain", sampler)
        cloudTones(ink.cloudPalette).forEachIndexed { i, rgb -> setColorUniform("c"+i, rgb or 0xff000000.toInt()) }
        setFloatUniform("exposure", if (ink.light) .97f else 1f)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = program }
    private val software by lazy { OrionCloudPainter(ink) }
    override fun draw(canvas: Canvas, motion: OrionFilmMotion, pixelsPerUnit: Float) {
        if (!canvas.isHardwareAccelerated) {
            software.draw(canvas,motion,pixelsPerUnit)
            return
        }
        val travel = motion.stageTime*.77f
        val px = motion.stagePanX
        val py = motion.stagePanY
        val lean = -.36f*cos(.55f*travel)-.22f*sin(.83f*travel)+.24f*px
        val tide = .14f+.16f*sin(.61f*travel)-.16f*sin(.93f*travel)+.20f*py+.18f*motion.level
        program.setFloatUniform("weather", travel, .26f*sin(.52f*travel)+.14f*px, lean, tide)
        program.setFloatUniform("gesture", px, py, .13f*motion.attention+.14f*motion.level)
        canvas.drawCircle(0f, 0f, 128f, paint)
    }
}

private const val CLOUD_SHADER = """
    uniform shader grain;
    layout(color) uniform half4 c0;
    layout(color) uniform half4 c1;
    layout(color) uniform half4 c2;
    layout(color) uniform half4 c3;
    uniform float4 weather;
    uniform float3 gesture;
    uniform float exposure;
    float sampleGrain(float x, float y) { return grain.eval(float2(x+.5,y+.5)).r-.5; }
    half4 main(float2 xy) {
        float2 uv=xy/128.0;
        float z=sqrt(max(0.0, 1.0-dot(uv,uv)));
        float px=uv.x*(1.12-.12*z)-.24*gesture.x*z;
        float py=uv.y+.12*(1.0-z)-.12*gesture.y*z;
        float travel=weather.x, drift=travel*7.2;
        float slow=sampleGrain(31.0*px+26.0+drift,35.0*py+61.0-drift*.42);
        float roll=sampleGrain(65.0*px+slow*61.0+drift*.76,55.0*(py+px*weather.y)-slow*42.0-drift*.53);
        float fray=sampleGrain(113.0*px+roll*41.0-drift*.46+52.0,126.0*py+36.0*slow+27.0+drift*.28);
        float slope=weather.w+weather.z*uv.x+.15*sin(2.6*uv.x-.64*travel)+.09*cos(4.0*uv.x+.53*travel)-py;
        float back=smoothstep(0.0,1.0,.58+slope+.63*slow+.24*roll+.08*z);
        float sky=.08+.15*clamp(.64-.30*px-.42*py,0.0,1.0)+.043*z+.13*slow+.085*roll;
        float clear=mix(sky,.785+.078*z,back);
        float lace=sampleGrain(150.0*(px-.43*py)+58.0*roll+17.0+drift*.5,82.0*py-89.0*slow+29.0*fray);
        float leading=smoothstep(0.0,1.0,.60+2.55*(slope+1.23*slow+.93*roll+.38*fray+.175*lace+gesture.z));
        float thinning=1.0-smoothstep(0.0,1.0,1.66*(slope+.54*slow+.30*roll-.20));
        float pocket=smoothstep(0.0,1.0,.35+2.25*roll-1.30*slow+.80*fray);
        float sun=clamp(.88+.10*z+.14*slow-.06*px-.19*pocket,0.0,1.0);
        float tone=clear+(1.0-clear)*leading*thinning*sun+.068*slow+.044*roll
            +4.0*leading*(1.0-leading)*(.091*fray+.05*lace);
        float k=3.0*exposure*clamp(tone,0.0,1.0);
        return k<1.0 ? mix(c0,c1,k) : (k<2.0 ? mix(c1,c2,k-1.0) : mix(c2,c3,k-2.0));
    }
"""

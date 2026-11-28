package network.orion.feature.home

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

enum class OrionPresencePosture(
    internal val separation: Float,
    internal val alignment: Float,
    internal val width: Float,
    internal val pace: Float,
) {
    IDLE(0f, 0f, 1f, .59f),
    WAITING(.03f, .59f, .69f, .15f),
    UNAVAILABLE(.12f, .20f, .77f, .26f),
    LISTENING(.54f, .12f, 1.03f, .83f),
    REVIEW(-.16f, .81f, .70f, .14f),
    COMPOSING(.03f, .44f, .85f, .35f),
    READING(.38f, .50f, .93f, .20f),
}

internal class OrionFilmMotion(initial: OrionPresencePosture) {
    var separation = initial.separation
        private set
    var alignment = initial.alignment
        private set
    var width = initial.width
        private set
    private var pace = initial.pace
    var time = 0f
        private set
    var stageTime = 0f
        private set
    var stagePanX = 0f
        private set
    var stagePanY = 0f
        private set
    private var stageAimX = 0f
    private var stageAimY = 0f
    var interacting = false
        private set
    private var engagement = 0f
    private var listeningMix = 0f
    var level = 0f
        private set
    var attention = .05f
        private set
    var editTime = 1f
        private set
    private var queuedEdit = false
    val voice = FloatArray(3)
    val panX = FloatArray(3)
    val panY = FloatArray(3)
    private val loudness = FloatArray(24)
    private var head = 0
    private var fraction = 0f
    private var listening = false
    var fingerX = 0f
        private set
    var fingerY = 0f
        private set
    private var aimX = 0f
    private var aimY = 0f
    private var pressed = false
    var pressure = 0f
        private set
    var releaseAge = 1f
        private set
    var releaseStrength = 0f
        private set

    // The renderer owns its snapshot. Input and sampling can continue while the
    // worker projects the previous frame, including its short delayed envelope.
    fun copyFrameFrom(source: OrionFilmMotion) {
        separation = source.separation
        alignment = source.alignment
        width = source.width
        time = source.time
        attention = source.attention
        level = source.level
        editTime = source.editTime
        pressure = source.pressure
        releaseAge = source.releaseAge
        releaseStrength = source.releaseStrength
        fingerX = source.fingerX
        fingerY = source.fingerY
        source.voice.copyInto(voice)
        source.panX.copyInto(panX)
        source.panY.copyInto(panY)
        source.loudness.copyInto(loudness)
        head = source.head
        fraction = source.fraction
        listening = source.listening
    }

    val breathingScale: Float get() {
        val inhale = .64f * sin(.97f * time - .45f) + .36f * sin(.56f * time + .8f)
        return 1f + .014f * inhale + .012f * level - .025f * alignment
    }

    fun edit() {
        if (editTime >= 1f) editTime = 0f else queuedEdit = true
    }

    fun contact(x: Float, y: Float, cloud: Boolean = false) {
        if (!interacting) engagement = 1f
        interacting = true
        val radius = if (cloud) 128f else OrionFilmMesh.RADIUS
        stageAimX = (x*radius/(128f*1.1f)).coerceIn(-1f,1f)
        stageAimY = (y*radius/(128f*1.1f)).coerceIn(-1f,1f)
        if (cloud || x*x+y*y > 1.05f) {
            liftFinger()
            return
        }
        if (!pressed) { fingerX = x; fingerY = y; releaseAge = 1f }
        pressed = true
        aimX = x
        aimY = y
    }

    fun release() {
        interacting = false
        stageAimX = 0f
        stageAimY = 0f
        liftFinger()
    }

    private fun liftFinger() {
        if (!pressed) return
        pressed = false
        releaseAge = 0f
        releaseStrength = maxOf(.38f, pressure)
    }

    fun sample(delaySeconds: Float): Float {
        if (!listening) return 0f
        val age = (delaySeconds * 30 - fraction).coerceIn(0f, (loudness.size - 2).toFloat())
        val whole = age.toInt()
        val i = (head - whole + loudness.size) % loudness.size
        val earlier = (i + loudness.size - 1) % loudness.size
        return loudness[i] + (loudness[earlier] - loudness[i]) * (age - whole)
    }

    fun advance(seconds: Float, posture: OrionPresencePosture, amplitude: Float, still: Boolean = false) {
        val dt = seconds.coerceIn(0f, .09f)
        val blend = if (still) 1f else 1f - exp(-dt * 3.9f)
        separation += (posture.separation - separation) * blend
        alignment += (posture.alignment - alignment) * blend
        width += (posture.width - width) * blend
        pace += (posture.pace - pace) * blend
        val speech = posture == OrionPresencePosture.LISTENING
        val volume = if (!speech) 0f else if (still) .42f else if (amplitude.isFinite()) amplitude.coerceIn(0f, 1f) else 0f
        level += (volume - level) * if (still) 1f else 1f - exp(-dt * if (volume > level) 12f else 4f)
        if (speech && !still) {
            fraction += dt * 30f
            while (fraction >= 1f) {
                head = (head + 1) % loudness.size
                loudness[head] = volume
                fraction--
            }
            listening = true
        } else if (listening) {
            loudness.fill(0f)
            fraction = 0f
            listening = false
        }
        val listeningTarget = if (speech) 1f else 0f
        listeningMix += (listeningTarget-listeningMix) * if (still) 1f else 1f-exp(-dt*if (speech) 3.2f else 1.7f)
        if (still) {
            stageTime = 0f
            stagePanX = 0f
            stagePanY = 0f
            release()
            engagement = 0f
            time = 0f
            pressure = 0f
            pressed = false
            releaseAge = 1f
        } else {
            stageTime += dt * (.61f + .39f*listeningMix + .89f*level)
            val glide = 1f-exp(-dt*6f)
            stagePanX += (stageAimX-stagePanX)*glide
            stagePanY += (stageAimY-stagePanY)*glide
            engagement *= exp(-dt*.74f)
            time += dt * (pace + .36f * level)
            pressure += ((if (pressed) 1f else 0f) - pressure) * (1f - exp(-dt * if (pressed) 13f else 6f))
            val follow = 1f - exp(-16f * dt)
            fingerX += (aimX - fingerX) * follow
            fingerY += (aimY - fingerY) * follow
            releaseAge = (releaseAge + dt / .85f).coerceAtMost(1f)
        }
        if (still || (posture != OrionPresencePosture.REVIEW && posture != OrionPresencePosture.COMPOSING)) {
            editTime = 1f
            queuedEdit = false
        } else {
            editTime = (editTime + dt).coerceAtMost(1f)
            if (editTime == 1f && queuedEdit) { editTime = 0f; queuedEdit = false }
        }
        val breath = .5f + .5f * sin(stageTime)
        attention = (.40f * breath * breath * breath + .28f * listeningMix + .49f * level + .35f * engagement).coerceIn(0f, 1f)
        for (i in voice.indices) {
            val rise = if (level > voice[i]) 13f - 3f*i else 4.6f - i
            val follow = if (still) 1f else 1f - exp(-dt * (8 - 2*i))
            voice[i] += (level - voice[i]) * if (still) 1f else 1f - exp(-dt * rise)
            panX[i] += (stagePanX - panX[i]) * follow
            panY[i] += (stagePanY - panY[i]) * follow
        }
    }
}

internal class OrionFilmMesh {
    companion object {
        const val ROWS = 33
        const val COLUMNS = 59
        const val RADIUS = 122f
        private val decay = FloatArray(4097) { exp(-it/128f) }

        // The latitude stays within ±3 radians even at full voice and touch.
        // A polynomial here saves a transcendental call for each of the 5,841 vertices.
        private fun latitudeSin(x: Float): Float {
            val sq = x*x
            val high = 1f/362880f + sq*(-1f/39916800f + sq/6227020800f)
            return x*(1f + sq*(-1f/6f + sq*(1f/120f + sq*(-1f/5040f + sq*high))))
        }

        private fun falloff(distance: Float): Float {
            if (distance >= 32f) return 0f
            val k = distance*128f
            val i = k.toInt()
            return decay[i] + (decay[i+1]-decay[i])*(k-i)
        }
    }
    private data class Sheet(val angle: Float, val fan: Float, val offset: Float, val lift: Float, val phase: Float,
        val twist: Float, val width: Float, val strength: Float)
    private val sheets = arrayOf(
        Sheet(-.92f, .30f, -.36f, .72f, .88f, 1.83f, .56f, .71f),
        Sheet(.44f, -.44f, .35f, .58f, -.73f, -2.08f, .66f, .67f),
        Sheet(-.29f, .49f, -.04f, .75f, .29f, 1.92f, .82f, 1f),
    )
    private val longitude = FloatArray(COLUMNS) { 2f * it / (COLUMNS - 1) - 1f }
    private val axis = FloatArray(COLUMNS) { sin(longitude[it] * PI.toFloat() * .5f) }
    private val span = FloatArray(COLUMNS) { cos(longitude[it] * PI.toFloat() * .5f) }
    private val across = FloatArray(ROWS) { 2f * it / (ROWS - 1) - 1f }
    val strands = Array(ROWS) { FloatArray(COLUMNS * 2) }
    val ink = FloatArray(ROWS)
    var glint = .46f
        private set
    var gleamCenter = 0
        private set
    var gleamIntensity = 0f
        private set
    fun strength(sheet: Int) = sheets[sheet].strength

    // Each strand ends on the rim. Its latitude describes the bend of the film;
    // rotation in the picture plane changes its direction without changing its radius.
    fun project(i: Int, motion: OrionFilmMotion) {
        val sheet = sheets[i]
        val direction = when (i) { 0 -> -1f; 1 -> 1f; else -> .22f }
        val progress = (motion.editTime - i*.055f) / .82f
        val gain = if (progress in 0f..1f) sin(PI.toFloat()*progress).let { it*it } else 0f
        val clock = motion.time * (.73f + .09f*i)
        val swell = sin(.72f*clock + sheet.phase)
        val voice = motion.voice[i]
        val opening = (.89f + .075f*swell + .16f*voice) * motion.width
        val tilt = sheet.angle + motion.alignment*(-.38f-sheet.angle) + motion.separation*.14f*direction +
            .085f*sin(.66f*clock+1.6f*i) + .16f*motion.panX[i] + .09f*motion.panY[i]
        val touched = motion.pressure > .004f || motion.releaseAge < 1f
        val front = .08f + 1.55f*motion.releaseAge
        val rebound = motion.releaseStrength*(1-motion.releaseAge)*(1-motion.releaseAge)
        for (c in 0 until COLUMNS) {
            val u = longitude[c]
            val depth = span[c]
            val travel = sin(2.7f*u-.88f*clock+sheet.phase)
            val breath = .5f+.5f*sin(.94f*motion.time-.71f*u-.32f*i)
            val wave = motion.sample(.025f+.18f*(u+1f)+.075f*i)
            val distance = (u+1.24f-2.48f*progress)/.42f
            val crease = if (gain > 0f) gain*exp(-distance*distance) else 0f
            val height = sheet.offset*(1-.4f*motion.alignment) + .55f*direction*motion.separation +
                sheet.lift*(1-.23f*motion.alignment)*sin(2.57f*u+sheet.phase+.27f*swell) +
                depth*(.12f*travel+.11f*(breath*breath-.36f)*(1-.75f*motion.alignment)+.23f*motion.panY[i]+.32f*wave*(direction-.47f*travel)-.23f*crease)
            val twist = sheet.twist*u+sheet.phase+.33f*sin(2.3f*u-.63f*clock+i) +
                .26f*motion.panX[i]+.24f*motion.attention+.13f*voice*travel+.43f*wave+.34f*crease
            val width = sheet.width*(opening+.16f*wave)*cos(twist)
            val bow = .23f*sin(2.45f*u+sheet.phase-.35f*clock)
            val angle = tilt+depth*(.22f*travel+.17f*motion.panX[i])
            val fan = sheet.fan*(.68f+.32f*u)*(1-.25f*motion.alignment)+.11f*sin(2f*u+sheet.phase-.54f*clock)
            // The angular step across a section is constant. Rotate its unit vector
            // incrementally instead of calling sin/cos twice per projected vertex.
            val step = 2f * fan / (ROWS - 1)
            val cosStep = cos(step)
            val sinStep = sin(step)
            var cs = cos(angle-fan)
            var sn = sin(angle-fan)
            for (r in 0 until ROWS) {
                val v = across[r]
                val y = depth * latitudeSin(height+width*v+bow*(1-v*v))
                var px = axis[c]*cs-y*sn
                var py = axis[c]*sn+y*cs
                if (touched) {
                    val dx = px-motion.fingerX
                    val dy = py-motion.fingerY
                    val d2 = dx*dx+dy*dy
                    var push = .21f*motion.pressure*falloff(6.5f*d2)
                    if (motion.releaseAge < 1f) {
                        val band = (sqrt(d2)-front)*5
                        push -= .16f*rebound*falloff(band*band)
                    }
                    push *= (1-px*px-py*py).coerceAtLeast(0f)*(.65f+.35f*v)
                    px -= sn*push
                    py += cs*push
                }
                strands[r][2*c] = px*RADIUS
                strands[r][2*c+1] = py*RADIUS
                val nextCos = cs*cosStep-sn*sinStep
                sn = sn*cosStep+cs*sinStep
                cs = nextCos
            }
        }
        glint = .46f+.15f*sin(.69f*clock+sheet.phase)+.07f*motion.panX[i]+.08f*voice
        for (r in ink.indices) {
            val highlight = .5f+.5f*cos(2.8f*across[r]+sheet.phase+.33f*swell)
            ink[r] = sheet.strength * if (r==0 || r==ROWS-1) .87f else .40f+.35f*highlight*highlight
        }
        val track = if (gain>0) .16f+.68f*progress else glint
        gleamCenter = ((COLUMNS-1)*track+.5f).toInt()
        gleamIntensity = .27f+.28f*voice+.33f*gain
    }
}

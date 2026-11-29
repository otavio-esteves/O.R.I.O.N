package network.orion.voice.service

import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.TimeSource
import network.orion.voice.ipc.OrionVoiceIntensity

/** Created only after the foreground client subscribes. Neither PCM nor a level history is retained. */
internal class OrionVisualVoiceMeter(private val publish: (Int) -> Unit) {
    private val start = TimeSource.Monotonic.markNow()
    private var last = 0L
    private var squares = 0L
    private var count = 0

    fun sample(pcm: ShortArray, offset: Int, length: Int, nowMs: Long = start.elapsedNow().inWholeMilliseconds) {
        for (i in offset until offset + length) {
            val value = pcm[i].toLong()
            squares += value * value
        }
        count += length
        if (count == 0 || nowMs - last < OrionVoiceIntensity.MIN_INTERVAL_MS) return
        val rms = sqrt(squares.toDouble() / count) / 32768.0
        val level = (rms * 4.4 * OrionVoiceIntensity.MAX_LEVEL).roundToInt().coerceIn(0, OrionVoiceIntensity.MAX_LEVEL)
        count = 0
        squares = 0
        last = nowMs
        publish(level)
    }
}

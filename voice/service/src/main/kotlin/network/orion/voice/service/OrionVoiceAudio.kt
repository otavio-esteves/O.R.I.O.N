package network.orion.voice.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlinx.coroutines.*

internal object OrionVoiceActivityDetection {
    const val sampleRate = 16_000
    const val maxSamples = 8 * sampleRate
    const val maxInteractiveSamples = 16 * sampleRate
    const val frameSamples = sampleRate / 50
    private const val minVoicedFrames = 6
    private const val minFrameLevel = 48

    /** Trim around speech and require at least 120 ms of voiced frames. Input is bounded mono PCM. */
    fun speech(input: ShortArray, size: Int): ShortArray? =
        speechRange(input, size)?.let { input.copyOfRange(it.first, it.last + 1) }

    fun speechRange(input: ShortArray, size: Int): IntRange? {
        require(size in 0..input.size && size <= maxInteractiveSamples)
        val levels = IntArray(size / frameSamples) { frame ->
            val start = frame * frameSamples
            var magnitude = 0
            for (index in start until start + frameSamples) magnitude += abs(input[index].toInt())
            magnitude / frameSamples
        }
        if (levels.size < minVoicedFrames) return null
        val orderedLevels = levels.sortedArray()
        val noiseFloor = orderedLevels[levels.size / 5]
        val threshold = maxOf(minFrameLevel, noiseFloor + maxOf(32, noiseFloor / 2))
        var first = -1
        var last = 0
        var voicedFrames = 0
        for (frame in levels.indices) {
            if (levels[frame] >= threshold) {
                if (first < 0) first = frame * frameSamples
                last = (frame + 1) * frameSamples
                voicedFrames++
            }
        }
        if (voicedFrames < minVoicedFrames) {
            // A tight cut can set the noise floor from speech itself. Keep the capture
            // when its envelope varies and consecutive frames have voiced frequencies.
            val upperLevel = orderedLevels[levels.size * 4 / 5]
            val minVariation = maxOf(8, noiseFloor / 8)
            if (noiseFloor < minFrameLevel || upperLevel - noiseFloor < minVariation) return null
            return if (hasSustainedVoicing(input, levels)) 0 until size else null
        }
        val padding = 2 * sampleRate / 5
        return (first - padding).coerceAtLeast(0) until (last + padding).coerceAtMost(size)
    }

    fun whisperWindows(input: ShortArray): List<IntRange> = buildList {
        require(input.size <= maxInteractiveSamples)
        var start = 0
        while (input.size - start > maxSamples) {
            val limit = start + maxSamples
            // Keep speech ahead of the endpoint's trailing padding in the final
            // window. A silence-only sliver can invalidate the entire decode.
            val latestCut = minOf(limit, input.size - sampleRate)
            val cut = (limit - sampleRate..latestCut step frameSamples).minBy { end ->
                var magnitude = 0
                for (index in end - frameSamples until end) magnitude += abs(input[index].toInt())
                magnitude
            }
            add(start until cut)
            start = cut
        }
        if (start < input.size) add(start until input.size)
    }

    private fun hasSustainedVoicing(input: ShortArray, levels: IntArray): Boolean {
        var voicedRun = 0
        for (frame in levels.indices) {
            val start = frame * frameSamples
            var negative = input[start] < 0
            var crossings = 0
            for (index in start + 1 until start + frameSamples) {
                val nextNegative = input[index] < 0
                if (negative != nextNegative) crossings++
                negative = nextNegative
            }
            // This band excludes mains hum and rapid sign changes from wideband noise.
            voicedRun = if (levels[frame] >= minFrameLevel && crossings in 3..40) voicedRun + 1 else 0
            if (voicedRun >= minVoicedFrames) return true
        }
        return false
    }
}

/** Android can supply silence while keeping the recorder in RECORDSTATE_RECORDING. */
internal inline fun checkedMicrophoneSpeech(speech: ShortArray?, isClientSilenced: () -> Boolean?): ShortArray? {
    if (speech == null && isClientSilenced() == true) throw SecurityException("Android silenced the microphone.")
    return speech
}

/** Keep a second of mono PCM16 in the native queue while the detector processes short reads. */
internal fun recorderBufferBytes(platformMinimum: Int): Int =
    maxOf(platformMinimum, OrionVoiceActivityDetection.sampleRate * Short.SIZE_BYTES)

internal class OrionVoiceRecorder(private val context: Context) {
    @SuppressLint("MissingPermission")
    suspend fun capture(
        finished: () -> Boolean,
        requireAuthority: () -> Unit,
        maxSamples: Int,
        visualMeter: (() -> OrionVisualVoiceMeter?)?,
        onRecognitionProfile: ((Boolean) -> Unit)? = null,
        listening: () -> Unit,
    ): ShortArray? = withContext(Dispatchers.IO) {
        val rate = OrionVoiceActivityDetection.sampleRate
        val channels = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Microphone unavailable.")
        val minimum = AudioRecord.getMinBufferSize(rate, channels, encoding)
        if (minimum <= 0) throw IllegalStateException("Unsupported microphone format.")
        val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channels).setEncoding(encoding).build())
            .setBufferSizeInBytes(recorderBufferBytes(minimum)).build()
        require(maxSamples in 1..OrionVoiceActivityDetection.maxInteractiveSamples)
        val raw = ShortArray(maxSamples + OrionSpeechEndpoint.finalPauseSamples)
        var vad: OrionSileroVad? = null
        var endpoint: OrionSpeechEndpoint? = null
        try {
            if (finished()) return@withContext null
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            vad = OrionSileroVad.open(context)
            val detector = OrionSpeechEndpoint(vad?.let { it::confidence })
            endpoint = detector
            requireAuthority()
            if (finished()) return@withContext null
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            listening()
            var count = 0
            var profilePending = onRecognitionProfile != null
            withTimeoutOrNull(raw.size * 1_000L / rate + 500) {
                while (!finished() && count < raw.size) {
                    currentCoroutineContext().ensureActive()
                    val read = recorder.read(raw, count, minOf(raw.size - count, rate / 50), AudioRecord.READ_NON_BLOCKING)
                    check(read >= 0)
                    if (read > 0 && !finished()) visualMeter?.invoke()?.sample(raw, count, read)
                    count += read
                    if (read > 0) {
                        val complete = detector.observe(raw, count)
                        if (profilePending) detector.shortTurnForRecognition()?.let { short ->
                            onRecognitionProfile?.invoke(short)
                            profilePending = false
                        }
                        if (complete || (count >= maxSamples && !detector.canFinishWithin(maxSamples))) break
                    }
                    if (read == 0) delay(10)
                }
            }
            if (finished() && count < raw.size) {
                requireAuthority()
                val pending = minOf(raw.size - count, recorder.bufferSizeInFrames)
                val read = recorder.read(raw, count, pending, AudioRecord.READ_NON_BLOCKING)
                if (read > 0) {
                    count += read
                    detector.observe(raw, count)
                }
            }
            if (profilePending) detector.shortTurnForRecognition(finished = true)?.let { short ->
                onRecognitionProfile?.invoke(short)
            }
            val speech = detector.finalUtterance(raw, count, maxSamples, manuallyFinished = finished())
            checkedMicrophoneSpeech(speech) { recorder.activeRecordingConfiguration?.isClientSilenced }
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                try { recorder.release() } finally {
                    raw.fill(0)
                    endpoint?.clear()
                    vad?.close()
                }
            }
        }
    }
}

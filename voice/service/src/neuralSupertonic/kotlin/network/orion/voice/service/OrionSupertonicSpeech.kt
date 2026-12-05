package network.orion.voice.service

import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig

internal val ORION_PACKAGED_SPEAKER = OrionNeuralSpeaker.SUPERTONIC

internal fun openOrionPackagedEngine(context: Context): OfflineTts {
    val model = OfflineTtsSupertonicModelConfig(
        durationPredictor = "$SUPERTONIC_ASSETS/duration_predictor.int8.onnx",
        textEncoder = "$SUPERTONIC_ASSETS/text_encoder.int8.onnx",
        vectorEstimator = "$SUPERTONIC_ASSETS/vector_estimator.int8.onnx",
        vocoder = "$SUPERTONIC_ASSETS/vocoder.int8.onnx",
        ttsJson = "$SUPERTONIC_ASSETS/tts.json",
        unicodeIndexer = "$SUPERTONIC_ASSETS/unicode_indexer.bin",
        voiceStyle = "$SUPERTONIC_ASSETS/voice.bin",
    )
    val power = context.getSystemService(PowerManager::class.java)
    val threads = if (Build.MODEL == "SM-G991B" && power != null && !power.isPowerSaveMode &&
        power.currentThermalStatus in PowerManager.THERMAL_STATUS_NONE..PowerManager.THERMAL_STATUS_LIGHT) 4 else 2
    return OfflineTts(context.assets, OfflineTtsConfig(
        model = OfflineTtsModelConfig(supertonic = model, numThreads = threads),
    ))
}

internal fun generateOrionPortugueseSpeech(engine: OfflineTts, speaker: OrionNeuralSpeaker, text: String): GeneratedAudio? =
    engine.generateWithConfig(text, GenerationConfig(
        sid = speaker.id, speed = speaker.speed, numSteps = 8, extra = mapOf("lang" to "pt"),
    ))

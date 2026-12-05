package network.orion.voice.service

import android.content.Context
import java.io.File
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts

internal val ORION_PACKAGED_SPEAKER = OrionNeuralSpeaker.KOKORO

internal fun openOrionPackagedEngine(context: Context) = openOrionKokoro(context, orionPronunciationData(context))

private fun orionPronunciationData(context: Context): String {
    val target = File(context.noBackupFilesDir, "orion_piper_1_6_1/espeak-ng-data")
    val path = installOrionVoiceDictionary(context, "espeak-ng-data", target)
    check(piperPhonemizeInitialize(path) >= 0) { "Portuguese pronunciation data unavailable" }
    return ""
}

internal fun generateOrionPortugueseSpeech(engine: OfflineTts, speaker: OrionNeuralSpeaker, text: String): GeneratedAudio? {
    val pronunciation = piperPhonemizeText(text, "pt-br") ?: return null
    val sentences = try {
        Array(pronunciation.numSentences) { pronunciation.getPhonemes(it) }
    } finally { pronunciation.close() }
    return try {
        if (sentences.isEmpty()) null else engine.generateWithConfig(text, GenerationConfig(
            speed = speaker.speed, sid = speaker.id, phonemeCodepoints = sentences,
        ))
    } finally { sentences.forEach { it.fill(0) } }
}

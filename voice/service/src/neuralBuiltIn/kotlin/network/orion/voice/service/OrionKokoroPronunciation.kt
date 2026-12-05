package network.orion.voice.service

import android.content.Context
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import java.io.File

internal val ORION_PACKAGED_SPEAKER = OrionNeuralSpeaker.KOKORO

internal fun openOrionPackagedEngine(context: Context) = openOrionKokoro(context, orionPronunciationData(context))

internal fun generateOrionPortugueseSpeech(engine: OfflineTts, speaker: OrionNeuralSpeaker, text: String): GeneratedAudio? =
    engine.generate(text, sid = speaker.id, speed = speaker.speed)

private fun orionPronunciationData(context: Context): String =
    installOrionVoiceDictionary(context, "$KOKORO_ASSETS/espeak-ng-data",
        File(context.noBackupFilesDir, "orion_kokoro_pronunciation_v1"))

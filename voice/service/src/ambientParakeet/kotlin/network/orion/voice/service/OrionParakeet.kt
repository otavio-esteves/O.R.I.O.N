package network.orion.voice.service

import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal object OrionParakeet {
    private const val encoder = "encoder.int8.onnx"
    private const val decoder = "decoder.int8.onnx"
    private const val joiner = "joiner.int8.onnx"
    private const val tokens = "tokens.txt"
    private data class ModelFile(val name: String, val bytes: Long, val sha256: String)

    private data class Weights(val asset: String, val files: List<ModelFile>)

    private val vocabulary = ModelFile(tokens, 93_939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d")
    private val multilingual = Weights("orion_voice/parakeet-v3", listOf(
        ModelFile(encoder, 652_282_294, "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
        ModelFile(decoder, 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
        ModelFile(joiner, 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
        vocabulary,
    ))
    private val portuguese = Weights("orion_voice/parakeet-pt-br", listOf(
        ModelFile(encoder, 652_282_302, "260aff7bf778b016b42385e186d88a57224bd6958001993dbb6070a9a75b6690"),
        ModelFile(decoder, 11_845_274, "6b77e877b1dc29ebead07c0f461a7385d1ac5f8eff5be6422fdddb390d4a9967"),
        ModelFile(joiner, 6_355_277, "eb365a33945103cb787aa849b344cbf2abc093b43211e3b969ff97be3fdfc0e4"),
        vocabulary,
    ))

    // A bundled profile takes precedence over files left by an earlier APK. Both profiles
    // share the existing private installation so an upgrade only retains one encoder.
    private fun bundled(context: Context) = listOf(portuguese, multilingual).firstOrNull { weights ->
        val names = context.assets.list(weights.asset).orEmpty().toSet()
        weights.files.all { it.name in names }
    }

    private fun installed(directory: File) = listOf(portuguese, multilingual).firstOrNull { weights ->
        weights.files.all { File(directory, it.name).length() == it.bytes }
    }

    private var verifiedWeights: Pair<File, List<Long>>? = null

    fun available(context: Context): Boolean {
        val directory = File(context.noBackupFilesDir, "orion_parakeet_v3")
        return installed(directory) != null || try { bundled(context) != null } catch (_: IOException) { false }
    }

    fun hasHeadroom(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return !memory.lowMemory && memory.availMem >= 1_400L * 1024 * 1024
    }

    @Synchronized fun verified(context: Context): File? {
        val directory = File(context.noBackupFilesDir, "orion_parakeet_v3")
        try {
            val packaged = bundled(context)
            val profile = packaged ?: installed(directory) ?: return null
            val files = profile.files
            val stamps = files.map { File(directory, it.name).lastModified() }
            if (verifiedWeights == (directory to stamps) && files.all { File(directory, it.name).length() == it.bytes }) {
                return directory
            }
            for (model in files) {
                val file = File(directory, model.name)
                if (!matches(file, model) && (packaged == null || !install(context, profile.asset, file, model))) return null
            }
            verifiedWeights = directory to files.map { File(directory, it.name).lastModified() }
            return directory
        } catch (_: IOException) {
            return null
        }
    }

    private fun install(context: Context, asset: String, file: File, model: ModelFile): Boolean {
        val dir = checkNotNull(file.parentFile)
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val staged = File(dir, ".${model.name}.part")
        try {
            context.assets.open("$asset/${model.name}", AssetManager.ACCESS_STREAMING).use { input ->
                staged.outputStream().use { output ->
                    input.copyTo(output, 64 * 1024)
                    output.fd.sync()
                }
            }
            if (!matches(staged, model)) return false
            Files.move(staged.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return true
        } finally {
            staged.delete()
        }
    }

    private fun matches(file: File, model: ModelFile): Boolean {
        if (!file.isFile || file.length() != model.bytes) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == model.sha256
    }

    @JvmOverloads
    fun open(directory: File, paths: Int = 1, shortTurn: Boolean = false): OrionLocalRecognition? = try {
        require(paths in 1..4)
        val activePaths = if (shortTurn) 5 else paths
        val config = OfflineRecognizerConfig(
            decodingMethod = if (activePaths == 1) "greedy_search" else "modified_beam_search",
            maxActivePaths = activePaths,
            hotwordsScore = 5.0f,
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(directory, encoder).absolutePath,
                    decoder = File(directory, decoder).absolutePath,
                    joiner = File(directory, joiner).absolutePath,
                ),
                tokens = File(directory, tokens).absolutePath,
                modelType = "nemo_transducer",
                numThreads = 3,
            ),
        )
        ParakeetRecognition(OfflineRecognizer(config = config), shortTurn, installed(directory) == portuguese)
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private class ParakeetRecognition(
        private val recognizer: OfflineRecognizer,
        private val shortTurn: Boolean,
        private val portugueseWeights: Boolean,
    ) : OrionLocalRecognition {
        override fun transcribe(pcm: ShortArray, withNameVocabulary: Boolean): String? {
            val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
            try {
                if (withNameVocabulary) {
                    check(shortTurn)
                    return decode(samples, addressAlternatives)
                }
                val ordinary = decode(samples)
                // The user can resume speaking after the first pause used for model preparation.
                if (!shortTurn || pcm.size > OrionVoiceActivityDetection.sampleRate * 4) return ordinary
                if (portugueseWeights) {
                    rereadShortStatement(ordinary, samples) { decode(it) }?.let { return it }
                    rereadNumericHalfHour(ordinary, samples) { decode(it) }?.let { return it }
                }
                if (ordinary != null && needsPresenceReading(ordinary, pcm.size)) {
                    return rereadPresence(ordinary) { decode(samples, addressAlternatives) }
                }
                rescoreInteractiveWord(ordinary) { word ->
                    val alternatives = when (word) {
                        OrionRecognitionWord.ADDRESS -> addressAlternatives
                        OrionRecognitionWord.REMINDER -> reminderAlternatives
                    }
                    optionalRecognition { decode(samples, alternatives) }
                }?.let { return it }
                val conversation = recognizeAddressedQuestion(ordinary) {
                    optionalRecognition { decode(samples, addressAlternatives) }
                }
                if (conversation != ordinary || pcm.size > OrionVoiceActivityDetection.sampleRate * 11 / 5) return conversation
                return recognizeShortName(ordinary) { optionalRecognition { decode(samples, nameAlternatives) } }
            } finally {
                samples.fill(0f)
            }
        }

        private fun decode(samples: FloatArray, alternatives: String? = null): String? {
            val stream = if (alternatives == null) recognizer.createStream() else recognizer.createStream(alternatives)
            try {
                stream.acceptWaveform(samples, OrionVoiceActivityDetection.sampleRate)
                recognizer.decode(stream)
                val result = recognizer.getResult(stream)
                val text = result.text.trim().takeIf { it.length <= 4096 } ?: return null
                return if (alternatives == null) text else nameAfterSilentRepetitions(
                    text, result.tokens, result.timestamps, samples,
                )
            } finally {
                stream.release()
            }
        }

        override fun close() = recognizer.release()
    }

    // Word pieces from the verified Parakeet v3 vocabulary. Phonetically similar
    // Portuguese words compete with the name rather than being rewritten as it.
    private const val addressAlternatives =
        "▁F ala :4\n▁O ri on :5\n▁O i :2\n▁O ri ent al :3\n▁A ri el :5\n▁Ar iel :5"
    private const val nameAlternatives =
        "▁O ri on :5\n▁O ri ent al :3\n▁O ri ente :3\n▁O ri undo :3\n▁Re uni ão :3\n▁Ol á :3\n▁O i :3\n▁A ri el :3"
    // "Tem brede" is an unrestricted reading of the spoken company names in pt-BR.
    // Allow that path to compete with "lembrete" on the same audio.
    private const val reminderAlternatives =
        "▁L em br ete :5\n▁l em br ete :5\n▁Em br id ge :3\n▁En br id ge :3\n▁T em ▁bre de :2"
}

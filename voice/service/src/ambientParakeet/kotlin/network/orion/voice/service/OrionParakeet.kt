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
    private const val asset = "orion_voice/parakeet-v3"
    private const val encoder = "encoder.int8.onnx"
    private const val decoder = "decoder.int8.onnx"
    private const val joiner = "joiner.int8.onnx"
    private const val tokens = "tokens.txt"
    private data class ModelFile(val name: String, val bytes: Long, val sha256: String)

    private val modelFiles = listOf(
        ModelFile(encoder, 652_282_294, "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
        ModelFile(decoder, 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
        ModelFile(joiner, 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
        ModelFile(tokens, 93_939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
    )

    private var verifiedWeights: Pair<File, List<Long>>? = null

    fun available(context: Context): Boolean {
        val directory = File(context.noBackupFilesDir, "orion_parakeet_v3")
        return modelFiles.all { File(directory, it.name).length() == it.bytes } ||
            runCatching {
                val bundled = context.assets.list(asset).orEmpty().toSet()
                modelFiles.all { it.name in bundled }
            }.getOrDefault(false)
    }

    fun hasHeadroom(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return !memory.lowMemory && memory.availMem >= 1_400L * 1024 * 1024
    }

    @Synchronized fun verified(context: Context): File? = try {
        val directory = File(context.noBackupFilesDir, "orion_parakeet_v3")
        val bundled = context.assets.list(asset).orEmpty().toSet()
        val stamps = modelFiles.map { File(directory, it.name).lastModified() }
        if (verifiedWeights == (directory to stamps) && modelFiles.all { File(directory, it.name).length() == it.bytes }) {
            directory
        } else {
            directory.takeIf {
                modelFiles.all { model ->
                    val file = File(directory, model.name)
                    matches(file, model) || (model.name in bundled && install(context, file, model))
                }
            }?.also {
                verifiedWeights = directory to modelFiles.map { File(directory, it.name).lastModified() }
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun install(context: Context, file: File, model: ModelFile): Boolean {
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

    fun open(directory: File, paths: Int = 1): OrionLocalRecognition? = try {
        require(paths in 1..4)
        val config = OfflineRecognizerConfig(
            decodingMethod = if (paths == 1) "greedy_search" else "modified_beam_search",
            maxActivePaths = paths,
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
        ParakeetRecognition(OfflineRecognizer(config = config))
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private class ParakeetRecognition(private val recognizer: OfflineRecognizer) : OrionLocalRecognition {
        override fun transcribe(pcm: ShortArray): String? {
            val stream = recognizer.createStream()
            val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
            try {
                stream.acceptWaveform(samples, OrionVoiceActivityDetection.sampleRate)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text.trim().takeIf { it.length <= 4096 }
            } finally {
                samples.fill(0f)
                stream.release()
            }
        }

        override fun close() = recognizer.release()
    }
}

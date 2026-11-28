package network.orion.voice.service

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.security.MessageDigest

/** Each capture coroutine owns the model and its recurrent state. */
internal class OrionSileroVad private constructor(private var handle: Long) : AutoCloseable {
    fun confidence(frame: ShortArray): Float? =
        OrionSileroVadNative.evaluate(handle, frame).takeIf { it in 0f..1f }

    fun reset() = OrionSileroVadNative.reset(handle)

    override fun close() {
        val current = handle
        handle = 0
        OrionSileroVadNative.release(current)
    }

    companion object {
        const val frameSamples = 512
        private const val asset = "orion_voice/ggml-silero-v6.2.0.bin"
        private const val bytes = 885_098
        private const val sha256 = "2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987"

        fun open(context: Context): OrionSileroVad? {
            return try {
                val model = ByteArray(bytes)
                DataInputStream(context.assets.open(asset)).use {
                    it.readFully(model)
                    if (it.read() != -1) return null
                }
                val hash = MessageDigest.getInstance("SHA-256").digest(model)
                if (hash.joinToString("") { "%02x".format(it) } != sha256) return null
                OrionSileroVadNative.create(model).takeIf { it != 0L }?.let(::OrionSileroVad)
            } catch (_: IOException) {
                null
            } catch (_: LinkageError) {
                null
            }
        }
    }
}

internal object OrionSileroVadNative {
    init { System.loadLibrary("orion_whisper") }
    external fun create(model: ByteArray): Long
    external fun evaluate(handle: Long, frame: ShortArray): Float
    external fun reset(handle: Long)
    external fun release(handle: Long)
}
